package io.github.chinmay28.homeapi.core

/** What the app does next, as [Failover] answers it. */
sealed interface FailoverStep {
    /** Nothing until the next tick. */
    data object Wait : FailoverStep

    /** Probe the server in use. */
    data object ProbeActive : FailoverStep

    /**
     * Probe these entries in this order, stop at the first healthy one, and
     * report it (or none) to [Failover.searched]. [Failover.firstHealthy] is
     * that loop.
     */
    data class Search(val candidates: List<Int>) : FailoverStep

    /** Open [to]'s start page, make it the server in use, announce and journal [event]. */
    data class Switch(val to: Int, val event: FailoverEvent) : FailoverStep

    /** Nothing answers: show "cannot reach" with Retry, announce and journal [event]. Once. */
    data class NoneReachable(val event: FailoverEvent) : FailoverStep

    /** Still nothing answers: keep showing what is shown, announce nothing. */
    data object StillNoneReachable : FailoverStep

    /** After none answered, the server in use answers again: open it again. Not a switch. */
    data object Recovered : FailoverStep
}

/**
 * The failover rules for "Connect to a server", as a state machine with no
 * threads and no I/O. The app runs a timer every [TICK_MS] while the page is
 * on screen, does the probes the steps ask for ([HealthProbe]), and feeds the
 * outcomes back; this decides what follows.
 *
 * - The server in use is probed every tick; a main-frame load failure in the
 *   web view counts as a failed probe and asks for another at once.
 * - It is given up on after [failuresToGiveUp] failures in a row, so one lost
 *   packet does not move anybody mid-edit.
 * - Then the other entries are probed in list order, skipping the one in
 *   use, and the first that answers becomes the server in use. The list is
 *   never reordered.
 * - If none answers, that is announced once; every tick then probes all
 *   entries in list order, and the first to answer is switched to — an
 *   ordinary failover — unless it is the one in use, which just reopens.
 * - No automatic fail-back: a server earlier in the list coming back does
 *   not move the person ([FAIL_BACK]).
 * - With one server there is nowhere to fail over to: it is not probed while
 *   its page loads, nothing is announced or journalled, and the app keeps its
 *   own "cannot reach" screen — but once a page has failed to load it is
 *   probed every tick and reopened when it answers again.
 * - After a page failed to load, the server in use answering a tick's probe
 *   reopens it ([FailoverStep.Recovered]); the immediate re-probe does not,
 *   so a page that fails while the health check passes reloads at most once a tick.
 */
class Failover(
    private val failuresToGiveUp: Int = FAILURES_TO_GIVE_UP,
    private val failBack: Boolean = FAIL_BACK,
) {
    enum class Phase { WATCHING, SEARCHING, NONE_REACHABLE }

    private enum class SearchFor { FAILOVER, RECOVERY, FAIL_BACK }

    var phase: Phase = Phase.WATCHING
        private set

    /** Failed probes of the server in use, in a row. */
    var failures: Int = 0
        private set

    private var lastFailure: ProbeFailure? = null

    /** A page of the server in use failed to load and has not been reopened since. */
    private var pageDown = false

    /** The probe asked for is the immediate re-probe after a load failure, not a tick's. */
    private var reprobing = false
    private var searchFor = SearchFor.FAILOVER

    /** The timer fired. */
    fun tick(list: ServerList): FailoverStep = when (phase) {
        Phase.SEARCHING -> FailoverStep.Wait
        Phase.NONE_REACHABLE -> search(SearchFor.RECOVERY, list.entries.indices.toList())
        Phase.WATCHING -> if (!applies(list) && !pageDown) {
            // One server whose page loaded: nothing to watch for.
            FailoverStep.Wait
        } else if (failBack && list.activeIndex > 0) {
            search(SearchFor.FAIL_BACK, (0 until list.activeIndex).toList())
        } else {
            FailoverStep.ProbeActive
        }
    }

    /** What probing the server in use found. */
    fun activeProbed(list: ServerList, result: ProbeResult): FailoverStep {
        if (phase != Phase.WATCHING) return FailoverStep.Wait
        return when (result) {
            is ProbeResult.Healthy -> {
                failures = 0
                lastFailure = null
                val immediate = reprobing
                reprobing = false
                if (pageDown && !immediate) {
                    pageDown = false
                    FailoverStep.Recovered
                } else {
                    FailoverStep.Wait
                }
            }
            is ProbeResult.Failed -> {
                reprobing = false
                failed(list, result.failure, again = false)
            }
        }
    }

    /** The web view could not load a page of the server in use: a failed probe, re-probed at once. */
    fun pageFailed(list: ServerList, failure: ProbeFailure): FailoverStep {
        if (phase != Phase.WATCHING) return FailoverStep.Wait
        pageDown = true
        return failed(list, failure, again = true).also { reprobing = it == FailoverStep.ProbeActive }
    }

    /** A page of the server in use loaded: nothing to reopen. */
    fun pageLoaded() {
        pageDown = false
    }

    /** The outcome of a [FailoverStep.Search]: the first healthy candidate, or null. */
    fun searched(list: ServerList, found: Int?, nowMs: Long): FailoverStep {
        if (phase != Phase.SEARCHING) return FailoverStep.Wait
        val from = list.active?.described ?: return reset().let { FailoverStep.Wait }
        val reason = lastFailure?.describe() ?: "unreachable"
        fun switchTo(to: Int, why: String = reason): FailoverStep {
            val event = FailoverEvent(nowMs, FailoverEvent.Kind.FAILOVER, from, list.entries[to].described, why)
            reset()
            return FailoverStep.Switch(to, event)
        }
        return when (searchFor) {
            SearchFor.FAILOVER -> if (found != null && found != list.activeIndex) {
                switchTo(found)
            } else if (!applies(list)) {
                // One server: nothing to announce; wait for it to answer again.
                phase = Phase.NONE_REACHABLE
                FailoverStep.StillNoneReachable
            } else {
                phase = Phase.NONE_REACHABLE
                FailoverStep.NoneReachable(FailoverEvent(nowMs, FailoverEvent.Kind.NONE_REACHABLE, from, null, reason))
            }
            SearchFor.RECOVERY -> when (found) {
                null -> {
                    phase = Phase.NONE_REACHABLE
                    FailoverStep.StillNoneReachable
                }
                list.activeIndex -> {
                    reset()
                    FailoverStep.Recovered
                }
                else -> switchTo(found)
            }
            SearchFor.FAIL_BACK -> if (found != null && found != list.activeIndex) {
                switchTo(found, "an earlier server answers again")
            } else {
                phase = Phase.WATCHING
                FailoverStep.ProbeActive
            }
        }
    }

    /**
     * A search's answer will never come (the screen went away mid-search):
     * back to where it started, so the next tick carries on.
     */
    fun interrupted() {
        if (phase != Phase.SEARCHING) return
        phase = if (searchFor == SearchFor.RECOVERY) Phase.NONE_REACHABLE else Phase.WATCHING
    }

    /** A fresh start: the person picked a server, or the list changed. */
    fun reset() {
        pageDown = false
        reprobing = false
        phase = Phase.WATCHING
        failures = 0
        lastFailure = null
    }

    private fun failed(list: ServerList, failure: ProbeFailure, again: Boolean): FailoverStep {
        failures++
        lastFailure = failure
        return when {
            failures >= failuresToGiveUp -> search(SearchFor.FAILOVER, list.others())
            again -> FailoverStep.ProbeActive
            else -> FailoverStep.Wait
        }
    }

    private fun search(kind: SearchFor, candidates: List<Int>): FailoverStep {
        phase = Phase.SEARCHING
        searchFor = kind
        return FailoverStep.Search(candidates)
    }

    companion object {
        /** How often the server in use is probed while the page is on screen. */
        const val TICK_MS = 15_000L

        /** Failed probes in a row before the server in use is given up on. */
        const val FAILURES_TO_GIVE_UP = 2

        /**
         * Whether the app goes back by itself to a server earlier in the list
         * once it answers again. Off: that would reload the page under the
         * person; they go back by picking it in the list.
         */
        const val FAIL_BACK = false

        /**
         * Failover needs somewhere to fail over to: two servers or more. With
         * one, the policy still runs, but only to reopen it after a failed load.
         */
        fun applies(list: ServerList): Boolean = list.size >= 2

        /** The search: [candidates] in order, the first [probe] finds healthy, or null. */
        fun firstHealthy(candidates: List<Int>, probe: (Int) -> ProbeResult): Int? =
            candidates.firstOrNull { probe(it) is ProbeResult.Healthy }
    }
}
