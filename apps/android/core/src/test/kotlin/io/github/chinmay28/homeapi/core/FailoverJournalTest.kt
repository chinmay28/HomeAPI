package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FailoverJournalTest {
    private fun event(at: Long, kind: FailoverEvent.Kind = FailoverEvent.Kind.FAILOVER) =
        FailoverEvent(at, kind, "http://a.local:9999", if (kind == FailoverEvent.Kind.FAILOVER) "B (http://b.local:9999)" else null, "timed out")

    @Test
    fun newestFirst() {
        val j = FailoverJournal().add(event(1)).add(event(2)).add(event(3))
        assertEquals(listOf(3L, 2L, 1L), j.events.map { it.atMs })
    }

    @Test
    fun keepsTwentyAndDropsTheOldest() {
        var j = FailoverJournal()
        for (t in 1L..20L) j = j.add(event(t))
        assertEquals(20, j.events.size)
        j = j.add(event(21))
        assertEquals(20, j.events.size)
        assertEquals(21L, j.events.first().atMs)
        assertEquals(2L, j.events.last().atMs)
    }

    @Test
    fun roundTripsBothKinds() {
        val j = FailoverJournal().add(event(1)).add(event(2, FailoverEvent.Kind.NONE_REACHABLE))
        val back = FailoverJournal.parse(j.toJson())
        assertEquals(j, back)
        assertNull(back.events[0].to)
        assertTrue(j.toJson().contains("\"kind\":\"none-reachable\""))
        assertTrue(j.toJson().contains("\"kind\":\"failover\""))
    }

    @Test
    fun aCorruptJournalIsDroppedNeverThrown() {
        assertTrue(FailoverJournal.parse(null).events.isEmpty())
        assertTrue(FailoverJournal.parse("").events.isEmpty())
        assertTrue(FailoverJournal.parse("{not json").events.isEmpty())
        assertTrue(FailoverJournal.parse("""{"events":[]}""").events.isEmpty())
        // Unreadable events are left out, the rest kept.
        val j = FailoverJournal.parse(
            """[1, "x", {"kind":"weird","at":5,"from":"a"}, {"kind":"failover","from":"a"},
               {"kind":"failover","at":7,"from":"a","to":"b","reason":"HTTP 503"}]""",
        )
        assertEquals(1, j.events.size)
        assertEquals("HTTP 503", j.events[0].reason)
    }

    @Test
    fun anOverlongStoredJournalIsCutToTwenty() {
        var big = FailoverJournal()
        for (t in 1L..20L) big = big.add(event(t))
        val text = big.toJson().removeSuffix("]") + "," + FailoverJournal().add(event(0)).toJson().removePrefix("[")
        val j = FailoverJournal.parse(text)
        assertEquals(20, j.events.size)
        assertEquals(1L, j.events.last().atMs)
    }

    @Test
    fun reasonsInPlainWords() {
        assertEquals("timed out", ProbeFailure.TimedOut.describe())
        assertEquals("connection refused", ProbeFailure.Refused.describe())
        assertEquals("name not found", ProbeFailure.NameNotFound.describe())
        assertEquals("HTTP 503", ProbeFailure.Http(503).describe())
        assertEquals("not a HomeAPI server", ProbeFailure.NotHomeApi.describe())
        assertEquals("certificate not trusted", ProbeFailure.Certificate.describe())
        assertEquals("no route to the server", ProbeFailure.NoRoute.describe())
        assertEquals("network is down", ProbeFailure.Other("network is down").describe())
        assertEquals("unreachable", ProbeFailure.Other("").describe())
    }
}
