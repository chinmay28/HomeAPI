package io.github.chinmay28.homeapi

import android.os.Handler
import android.os.Looper
import io.github.chinmay28.homeapi.core.Failover
import io.github.chinmay28.homeapi.core.FailoverEvent
import io.github.chinmay28.homeapi.core.FailoverStep
import io.github.chinmay28.homeapi.core.HealthProbe
import io.github.chinmay28.homeapi.core.ProbeFailure
import io.github.chinmay28.homeapi.core.ServerList
import java.util.concurrent.Executors

/**
 * Runs [Failover] for one server list while the page is on screen: the timer
 * on the main thread, the probes on one background thread, and whatever the
 * policy answers handed to [listener] (with one server, only reopening it
 * after a failed load). Every decision is the policy's; this
 * only carries them out. [start] in onResume, [stop] in onPause — nothing
 * probes while the app is in the background — and [close] when done.
 */
class FailoverMonitor(val list: ServerList, private val listener: Listener) {
    interface Listener {
        fun onFailover(to: Int, event: FailoverEvent)
        fun onNoneReachable(event: FailoverEvent)
        fun onRecovered()
    }

    private val policy = Failover()
    private val probe = HealthProbe()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var running = false

    /** Bumped by [stop], so an answer that arrives after it is dropped. */
    private var generation = 0

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            act(policy.tick(list))
            main.postDelayed(this, Failover.TICK_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        main.post(tick)
    }

    fun stop() {
        if (!running) return
        running = false
        generation++
        main.removeCallbacks(tick)
        policy.interrupted()
    }

    fun close() {
        stop()
        worker.shutdownNow()
    }

    /** The web view could not load a page of the server in use. */
    fun pageFailed(failure: ProbeFailure) {
        if (running) act(policy.pageFailed(list, failure))
    }

    /** A page of the server in use loaded. */
    fun pageLoaded() = policy.pageLoaded()

    /** Retry, pressed: a tick now, and the next one a full interval later. */
    fun retryNow() {
        if (!running) return
        main.removeCallbacks(tick)
        tick.run()
    }

    private fun act(step: FailoverStep) {
        when (step) {
            FailoverStep.Wait, FailoverStep.StillNoneReachable -> Unit
            FailoverStep.ProbeActive -> {
                val origin = list.active?.origin ?: return
                inBackground({ probe.probe(origin) }) { act(policy.activeProbed(list, it)) }
            }
            is FailoverStep.Search -> inBackground({
                Failover.firstHealthy(step.candidates) { probe.probe(list.entries[it].origin) }
            }) { act(policy.searched(list, it, System.currentTimeMillis())) }
            is FailoverStep.Switch -> listener.onFailover(step.to, step.event)
            is FailoverStep.NoneReachable -> listener.onNoneReachable(step.event)
            FailoverStep.Recovered -> listener.onRecovered()
        }
    }

    private fun <T> inBackground(work: () -> T, then: (T) -> Unit) {
        val asked = generation
        runCatching {
            worker.execute {
                val result = work()
                main.post { if (running && asked == generation) then(result) }
            }
        }
    }
}
