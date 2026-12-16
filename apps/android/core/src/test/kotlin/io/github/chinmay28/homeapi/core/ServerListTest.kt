package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerListTest {
    private fun list(vararg addresses: String): ServerList =
        addresses.fold(ServerList.EMPTY) { l, a -> l.add(a).getOrThrow() }

    private fun ServerList.addresses() = entries.map { it.origin.toString() }

    @Test
    fun addReadsAddressesAsTheSingleAddressWasRead() {
        val l = list("pi.local", "https://home.example.com/some/path")
        assertEquals(listOf("http://pi.local:9999", "https://home.example.com"), l.addresses())
        assertTrue(ServerList.EMPTY.add("").isFailure)
        assertTrue(ServerList.EMPTY.add("ftp://x").isFailure)
        assertTrue(ServerList.EMPTY.add("http://me:pw@pi.local").isFailure)
    }

    @Test
    fun theFirstAddedIsInUseAndLaterOnesDoNotTakeOver() {
        val l = list("pi.local")
        assertEquals("http://pi.local:9999", l.active!!.origin.toString())
        assertEquals(0, l.add("nas.local").getOrThrow().activeIndex)
        assertNull(ServerList.EMPTY.active)
    }

    @Test
    fun theSameOriginTwiceIsRefused() {
        val l = list("pi.local")
        // Different spellings of one server.
        for (same in listOf("pi.local", "http://pi.local:9999", "PI.local:9999/", " pi.local ")) {
            val e = l.add(same).exceptionOrNull()
            assertTrue(same, e is ServerList.Duplicate)
            assertEquals("http://pi.local:9999 is already in the list.", e!!.message)
        }
        // Another port is another server.
        assertEquals(2, l.add("pi.local:8080").getOrThrow().size)
    }

    @Test
    fun namesAreTrimmedAndLabelTheEntry() {
        val l = ServerList.EMPTY.add("pi.local", "  Kitchen Pi ").getOrThrow().add("nas.local:8080").getOrThrow()
        assertEquals("Kitchen Pi", l.entries[0].name)
        assertEquals("Kitchen Pi", l.entries[0].label)
        assertEquals("Kitchen Pi (http://pi.local:9999)", l.entries[0].described)
        assertEquals("nas.local:8080", l.entries[1].label)
        assertEquals("http://nas.local:8080", l.entries[1].described)
    }

    @Test
    fun editKeepsThePlaceAndRefusesAnotherEntrysOrigin() {
        val l = list("a.local", "b.local", "c.local").use(1)
        val edited = l.edit(1, "b2.local", "B").getOrThrow()
        assertEquals(listOf("http://a.local:9999", "http://b2.local:9999", "http://c.local:9999"), edited.addresses())
        assertEquals(1, edited.activeIndex)
        // Its own address again is not a duplicate; somebody else's is.
        assertTrue(l.edit(1, "b.local", "renamed").isSuccess)
        assertTrue(l.edit(1, "c.local").exceptionOrNull() is ServerList.Duplicate)
        assertTrue(l.edit(5, "d.local").isFailure)
    }

    @Test
    fun removeKeepsTheServerInUseWhenAnotherGoes() {
        val l = list("a.local", "b.local", "c.local").use(2)
        val r = l.remove(0, inServerMode = true).getOrThrow()
        assertEquals(listOf("http://b.local:9999", "http://c.local:9999"), r.addresses())
        assertEquals("http://c.local:9999", r.active!!.origin.toString())
        assertEquals(2, l.remove(1, inServerMode = true).getOrThrow().size)
        assertEquals("http://c.local:9999", l.remove(1, inServerMode = true).getOrThrow().active!!.origin.toString())
    }

    @Test
    fun removingTheServerInUseMovesToTheOneTakingItsPlace() {
        val l = list("a.local", "b.local", "c.local")
        assertEquals("http://b.local:9999", l.use(1).let { it.remove(0, true).getOrThrow().active!!.origin.toString() })
        assertEquals("http://c.local:9999", l.use(1).remove(1, true).getOrThrow().active!!.origin.toString())
        // The last one in use goes: the one before it now.
        assertEquals("http://b.local:9999", l.use(2).remove(2, true).getOrThrow().active!!.origin.toString())
    }

    @Test
    fun theLastServerStaysWhileConnectingToAServer() {
        val l = list("a.local")
        assertTrue(l.remove(0, inServerMode = true).exceptionOrNull() is ServerList.LastServer)
        // On the phone, the list may go empty; the switch then asks for an address.
        assertTrue(l.remove(0, inServerMode = false).getOrThrow().isEmpty())
    }

    @Test
    fun moveReordersAndTheServerInUseStaysInUse() {
        val l = list("a.local", "b.local", "c.local").use(0)
        val down = l.move(0, +1)
        assertEquals(listOf("http://b.local:9999", "http://a.local:9999", "http://c.local:9999"), down.addresses())
        assertEquals(1, down.activeIndex)
        val up = l.move(2, -1)
        assertEquals(listOf("http://a.local:9999", "http://c.local:9999", "http://b.local:9999"), up.addresses())
        assertEquals(0, up.activeIndex)
        // Off either end: unchanged.
        assertEquals(l, l.move(0, -1))
        assertEquals(l, l.move(2, +1))
    }

    @Test
    fun othersAreEveryEntryButTheOneInUseInListOrder() {
        val l = list("a.local", "b.local", "c.local", "d.local")
        assertEquals(listOf(1, 2, 3), l.others())
        assertEquals(listOf(0, 1, 3), l.use(2).others())
        assertEquals(emptyList<Int>(), list("a.local").others())
    }

    @Test
    fun useOrAddPicksAnExistingEntryOrAppendsOne() {
        val l = list("a.local", "b.local")
        val again = l.useOrAdd("http://b.local:9999").getOrThrow()
        assertEquals(2, again.size)
        assertEquals(1, again.activeIndex)
        val added = l.useOrAdd("c.local").getOrThrow()
        assertEquals(3, added.size)
        assertEquals(2, added.activeIndex)
        assertTrue(l.useOrAdd("ftp://nope").isFailure)
    }

    @Test
    fun jsonRoundTrips() {
        val l = ServerList.EMPTY.add("pi.local", "Pi").getOrThrow().add("https://home.example.com").getOrThrow().use(1)
        assertEquals(l, ServerList.fromJson(l.toJson()))
        assertEquals(ServerList.EMPTY, ServerList.fromJson(ServerList.EMPTY.toJson()))
    }

    @Test
    fun theUpgradeMakesTheSavedAddressTheOnlyEntry() {
        val up = ServerList.restore(json = null, legacyAddress = "http://pi.local:9999")
        assertEquals(listOf("http://pi.local:9999"), up.addresses())
        assertEquals(0, up.activeIndex)
        assertEquals("", up.entries[0].name)
        assertTrue(ServerList.restore(null, null).isEmpty())
        assertTrue(ServerList.restore(null, "").isEmpty())
        assertTrue(ServerList.restore(null, "ftp://bad").isEmpty())
    }

    @Test
    fun aSavedListWinsOverTheOldAddress() {
        val saved = list("a.local", "b.local").use(1).toJson()
        val r = ServerList.restore(saved, legacyAddress = "http://zzz.local:9999")
        assertEquals(listOf("http://a.local:9999", "http://b.local:9999"), r.addresses())
        assertEquals(1, r.activeIndex)
    }

    @Test
    fun aDamagedSavedListNeverThrows() {
        assertEquals(listOf("http://old.local:9999"), ServerList.restore("not json", "old.local").addresses())
        assertEquals(listOf("http://old.local:9999"), ServerList.restore("""{"servers":7}""", "old.local").addresses())
        // Unreadable entries and duplicates are skipped; the active index follows its entry.
        val r = ServerList.restore(
            """{"active":3,"servers":[{"address":"a.local"},{"address":"ftp://x"},"junk",{"address":"c.local","name":"C"},{"address":"http://a.local:9999"}]}""",
            null,
        )
        assertEquals(listOf("http://a.local:9999", "http://c.local:9999"), r.addresses())
        assertEquals(1, r.activeIndex)
        assertEquals(0, ServerList.restore("""{"active":99,"servers":[{"address":"a.local"}]}""", null).activeIndex)
    }
}
