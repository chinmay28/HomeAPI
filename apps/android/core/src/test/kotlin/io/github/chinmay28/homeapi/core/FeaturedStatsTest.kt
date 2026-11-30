package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** frontend/src/pages/Dashboard.test.js's featured-stats cases, for the phone. */
class FeaturedStatsTest {
    private val cats = listOf(CategoryInfo("config", 2), CategoryInfo("watchlist", 5))
    private val t = Instant.parse("2026-11-30T00:00:00Z")
    private fun entry(key: String, value: String) = Entry(7, "watchlist", key, value, t, t)

    @Test
    fun aFreshInstallShowsTheDefaultThree() {
        val cards = FeaturedStats.cards(FeaturedStats.read(null), cats, emptyMap(), "v1")
        assertEquals(listOf("Total entries" to "7", "Categories" to "2", "Server" to "On this phone"), cards.map { it.label to it.value })
    }

    @Test
    fun aCorruptPreferenceFallsBackToTheDefaults() {
        assertEquals(FeaturedStats.DEFAULT, FeaturedStats.read("{not json"))
        assertEquals(FeaturedStats.DEFAULT, FeaturedStats.read("""{"a":1}"""))
        assertEquals(listOf("total"), FeaturedStats.read("""["total", 3, null]"""))
    }

    @Test
    fun theChoiceRoundTripsAsTheWebGuiStoresIt() {
        val ids = listOf("total", "category:watchlist", "entry:tickers")
        assertEquals("""["total","category:watchlist","entry:tickers"]""", FeaturedStats.write(ids))
        assertEquals(ids, FeaturedStats.read(FeaturedStats.write(ids)))
    }

    @Test
    fun tickingAppendsAndUntickingRemoves() {
        assertEquals(listOf("total", "largest"), FeaturedStats.toggle(listOf("total"), "largest"))
        assertEquals(listOf("largest"), FeaturedStats.toggle(listOf("total", "largest"), "total"))
    }

    @Test
    fun categoryAndLargestCards() {
        val cards = FeaturedStats.cards(listOf("category:config", "largest"), cats, emptyMap(), "v1")
        assertEquals(FeaturedStats.Card("category:config", "config", "2", sub = "entries"), cards[0])
        assertEquals(FeaturedStats.Card("largest", "Largest category", "watchlist", sub = "5 entries"), cards[1])
    }

    @Test
    fun staleIdsAreSkippedNotCrashedOn() {
        val cards = FeaturedStats.cards(listOf("category:gone", "entry:gone", "from-a-newer-build", "largest"), emptyList(), mapOf("gone" to null), "v1")
        assertTrue(cards.isEmpty())
    }

    @Test
    fun pinnedEntries() {
        val loading = FeaturedStats.cards(listOf("entry:tickers"), cats, emptyMap(), "v1").single()
        assertEquals("…", loading.value)

        val short = FeaturedStats.cards(listOf("entry:tickers"), cats, mapOf("tickers" to entry("tickers", "AAPL")), "v1").single()
        assertEquals(FeaturedStats.Card("entry:tickers", "tickers", "AAPL", sub = "watchlist", entryId = 7), short)

        val long = FeaturedStats.cards(listOf("entry:n"), cats, mapOf("n" to entry("n", "x".repeat(200))), "v1").single()
        assertTrue(long.long)
        assertEquals(FeaturedStats.VALUE_MAX + 1, long.value.length)

        val empty = FeaturedStats.cards(listOf("entry:e"), cats, mapOf("e" to entry("e", "")), "v1").single()
        assertEquals("—", empty.value)
    }
}
