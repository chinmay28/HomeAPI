package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FailoverTest {
    private val list = listOf("a.local", "b.local", "c.local")
        .fold(ServerList.EMPTY) { l, a -> l.add(a).getOrThrow() }
    private val ok = ProbeResult.Healthy("v1")
    private val down = ProbeResult.Failed(ProbeFailure.TimedOut)

    @Test
    fun aTickProbesTheServerInUse() {
        assertEquals(FailoverStep.ProbeActive, Failover().tick(list))
    }

    @Test
    fun oneFailedProbeDoesNotMoveAnybody() {
        val f = Failover()
        assertEquals(FailoverStep.Wait, f.activeProbed(list, down))
        assertEquals(1, f.failures)
        assertEquals(Failover.Phase.WATCHING, f.phase)
    }

    @Test
    fun aHealthyAnswerResetsTheCount() {
        val f = Failover()
        f.activeProbed(list, down)
        f.activeProbed(list, ok)
        assertEquals(0, f.failures)
        assertEquals(FailoverStep.Wait, f.activeProbed(list, down))
    }

    @Test
    fun twoInARowSearchTheOthersInListOrderSkippingTheOneInUse() {
        val f = Failover()
        f.activeProbed(list, down)
        assertEquals(FailoverStep.Search(listOf(1, 2)), f.activeProbed(list, down))
        assertEquals(Failover.Phase.SEARCHING, f.phase)
        val f2 = Failover()
        val inUse = list.use(1)
        f2.activeProbed(inUse, down)
        assertEquals(FailoverStep.Search(listOf(0, 2)), f2.activeProbed(inUse, down))
    }

    @Test
    fun aPageLoadFailureCountsAndAsksForAnotherProbeAtOnce() {
        val f = Failover()
        assertEquals(FailoverStep.ProbeActive, f.pageFailed(list, ProbeFailure.Refused))
        assertEquals(FailoverStep.Search(listOf(1, 2)), f.activeProbed(list, ProbeResult.Failed(ProbeFailure.Refused)))
        // A load failure on top of a failed probe is the second in a row.
        val g = Failover()
        g.activeProbed(list, down)
        assertEquals(FailoverStep.Search(listOf(1, 2)), g.pageFailed(list, ProbeFailure.NameNotFound))
    }

    @Test
    fun theFirstHealthyCandidateIsSwitchedToAndJournalled() {
        val f = Failover()
        f.activeProbed(list, down)
        f.activeProbed(list, ProbeResult.Failed(ProbeFailure.Http(503)))
        val step = f.searched(list, found = 2, nowMs = 1234)
        assertEquals(
            FailoverStep.Switch(2, FailoverEvent(1234, FailoverEvent.Kind.FAILOVER, "http://a.local:9999", "http://c.local:9999", "HTTP 503")),
            step,
        )
        assertEquals(Failover.Phase.WATCHING, f.phase)
        assertEquals(0, f.failures)
    }

    @Test
    fun firstHealthyProbesInOrderAndStopsAtTheFirst() {
        val asked = mutableListOf<Int>()
        val found = Failover.firstHealthy(listOf(1, 2, 3)) { asked += it; if (it >= 2) ok else down }
        assertEquals(2, found)
        assertEquals(listOf(1, 2), asked)
        assertEquals(null, Failover.firstHealthy(listOf(1, 2)) { down })
    }

    @Test
    fun noneReachableIsAnnouncedOnce() {
        val f = Failover()
        f.activeProbed(list, down)
        f.activeProbed(list, down)
        val step = f.searched(list, found = null, nowMs = 99)
        assertEquals(FailoverStep.NoneReachable(FailoverEvent(99, FailoverEvent.Kind.NONE_REACHABLE, "http://a.local:9999", null, "timed out")), step)
        assertEquals(Failover.Phase.NONE_REACHABLE, f.phase)
        // Every tick now probes all of them, in list order, and says nothing new.
        assertEquals(FailoverStep.Search(listOf(0, 1, 2)), f.tick(list))
        assertEquals(FailoverStep.StillNoneReachable, f.searched(list, null, 100))
        assertEquals(FailoverStep.Search(listOf(0, 1, 2)), f.tick(list))
        assertEquals(FailoverStep.StillNoneReachable, f.searched(list, null, 115))
    }

    @Test
    fun recoveringToAnotherServerIsAnOrdinaryFailover() {
        val f = noneReachable()
        f.tick(list)
        val step = f.searched(list, found = 1, nowMs = 500)
        assertEquals(FailoverStep.Switch(1, FailoverEvent(500, FailoverEvent.Kind.FAILOVER, "http://a.local:9999", "http://b.local:9999", "timed out")), step)
        assertEquals(Failover.Phase.WATCHING, f.phase)
    }

    @Test
    fun theServerInUseComingBackJustReopensIt() {
        val f = noneReachable()
        f.tick(list)
        assertEquals(FailoverStep.Recovered, f.searched(list, found = 0, nowMs = 500))
        assertEquals(FailoverStep.ProbeActive, f.tick(list))
    }

    @Test
    fun whileNoneIsReachableALoadFailureChangesNothing() {
        val f = noneReachable()
        assertEquals(FailoverStep.Wait, f.pageFailed(list, ProbeFailure.Refused))
        assertEquals(FailoverStep.Wait, f.activeProbed(list, down))
    }

    @Test
    fun oneServerAloneHasNowhereToGo() {
        val one = ServerList.migrate("a.local")
        assertFalse(Failover.applies(one))
        assertTrue(Failover.applies(list))
        val f = Failover()
        f.activeProbed(one, down)
        assertEquals(FailoverStep.Search(emptyList()), f.activeProbed(one, down))
        assertTrue(f.searched(one, null, 1) is FailoverStep.NoneReachable)
    }

    @Test
    fun noAutomaticFailBack() {
        assertFalse(Failover.FAIL_BACK)
        // On the third server, the first answering again moves nobody: the tick only probes the one in use.
        val onC = list.use(2)
        val f = Failover()
        assertEquals(FailoverStep.ProbeActive, f.tick(onC))
        assertEquals(FailoverStep.Wait, f.activeProbed(onC, ok))
        assertEquals(FailoverStep.ProbeActive, f.tick(onC))
    }

    @Test
    fun failBackIsOneSwitchAway() {
        val onC = list.use(2)
        val f = Failover(failBack = true)
        assertEquals(FailoverStep.Search(listOf(0, 1)), f.tick(onC))
        assertEquals(FailoverStep.ProbeActive, f.searched(onC, null, 1))
        assertEquals(FailoverStep.Search(listOf(0, 1)), f.tick(onC))
        val step = f.searched(onC, 0, 2) as FailoverStep.Switch
        assertEquals(0, step.to)
        // At the top of the list there is nothing to go back to.
        assertEquals(FailoverStep.ProbeActive, Failover(failBack = true).tick(list))
    }

    @Test
    fun ticksAndFailuresWaitWhileASearchRuns() {
        val f = Failover()
        f.activeProbed(list, down)
        f.activeProbed(list, down)
        assertEquals(FailoverStep.Wait, f.tick(list))
        assertEquals(FailoverStep.Wait, f.pageFailed(list, ProbeFailure.Refused))
        assertEquals(FailoverStep.Wait, f.activeProbed(list, down))
    }

    @Test
    fun anInterruptedSearchCarriesOnAtTheNextTick() {
        val f = Failover()
        f.activeProbed(list, down)
        f.activeProbed(list, down)
        f.interrupted()
        assertEquals(Failover.Phase.WATCHING, f.phase)
        assertEquals(FailoverStep.ProbeActive, f.tick(list))
        // Still two or more in a row: the next failure searches again.
        assertEquals(FailoverStep.Search(listOf(1, 2)), f.activeProbed(list, down))

        val g = noneReachable()
        g.tick(list)
        g.interrupted()
        assertEquals(Failover.Phase.NONE_REACHABLE, g.phase)
        assertEquals(FailoverStep.Search(listOf(0, 1, 2)), g.tick(list))
    }

    @Test
    fun aSearchAnswerNobodyAskedForIsIgnored() {
        assertEquals(FailoverStep.Wait, Failover().searched(list, 1, 1))
    }

    @Test
    fun resetForgetsEverything() {
        val f = noneReachable()
        f.reset()
        assertEquals(Failover.Phase.WATCHING, f.phase)
        assertEquals(0, f.failures)
        assertEquals(FailoverStep.ProbeActive, f.tick(list))
    }

    private fun noneReachable(): Failover = Failover().also {
        it.activeProbed(list, down)
        it.activeProbed(list, down)
        it.searched(list, null, 1)
    }
}
