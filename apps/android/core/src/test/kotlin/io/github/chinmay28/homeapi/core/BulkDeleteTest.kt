package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** internal/db/bulkdelete_test.go, case for case. */
class BulkDeleteTest {
    private fun seeded(): HomeApi = HomeApi(MemoryEntryStore()).apply {
        create("watchlist", "AAPL", "Apple Inc.")
        create("watchlist", "GOOGL", "Google LLC")
        create("watchlist", "MSFT", "Microsoft Corp.")
        create("config", "thermostat", "72")
        create("config", "apple_tv", "living room")
        create("notes", "groceries", "milk, eggs")
    }

    private fun HomeApi.count() = list(perPage = 200).total

    @Test
    fun bulkDeleteEntries() {
        val cases = listOf(
            Triple("by single key", BulkDeleteParams(keys = listOf("AAPL")), listOf("AAPL")),
            Triple("by multiple keys", BulkDeleteParams(keys = listOf("AAPL", "GOOGL")), listOf("AAPL", "GOOGL")),
            Triple("unknown key deletes nothing", BulkDeleteParams(keys = listOf("NOPE")), listOf()),
            Triple("by category", BulkDeleteParams(category = "watchlist"), listOf("AAPL", "GOOGL", "MSFT")),
            Triple("by search matches key and value", BulkDeleteParams(search = "apple"), listOf("AAPL", "apple_tv")),
            Triple("search narrowed by category", BulkDeleteParams(category = "config", search = "apple"), listOf("apple_tv")),
            Triple("keys narrowed by category", BulkDeleteParams(category = "config", keys = listOf("AAPL", "thermostat")), listOf("thermostat")),
            Triple("keys and ids are combined", BulkDeleteParams(keys = listOf("AAPL"), ids = listOf(4)), listOf("AAPL", "thermostat")),
            Triple("all deletes everything", BulkDeleteParams(all = true), listOf("AAPL", "GOOGL", "MSFT", "thermostat", "apple_tv", "groceries")),
        )
        for ((name, params, keys) in cases) {
            val api = seeded()
            val r = api.bulkDelete(params)
            assertEquals(name, keys.size, r.deleted)
            assertEquals(name, keys.size, r.matched)
            assertFalse(name, r.dryRun)
            assertEquals(name, keys.toSet(), r.entries.map { it.key }.toSet())
            assertTrue(name, r.entries.all { it.id != 0L && it.category.isNotEmpty() })
            // Matched in id order, as the server reports them.
            assertEquals(name, r.entries.map { it.id }.sorted(), r.entries.map { it.id })
            assertEquals(name, 6 - keys.size, api.count())
        }
    }

    @Test
    fun dryRun() {
        val api = seeded()
        val r = api.bulkDelete(BulkDeleteParams(category = "watchlist", dryRun = true))
        assertTrue(r.dryRun)
        assertEquals(3, r.matched)
        assertEquals(0, r.deleted)
        assertEquals(3, r.entries.size)
        assertEquals(6, api.count())
    }

    @Test
    fun noSelector() {
        val api = seeded()
        assertThrows(ValidationException::class.java) { api.bulkDelete(BulkDeleteParams()) }
        assertThrows(ValidationException::class.java) { api.bulkDelete(BulkDeleteParams(dryRun = true)) }
        assertEquals(6, api.count())
    }

    @Test
    fun duplicateKeysDeleteOnce() {
        val api = seeded()
        assertEquals(1, api.bulkDelete(BulkDeleteParams(keys = listOf("AAPL", "AAPL"), ids = listOf(1))).deleted)
        assertEquals(5, api.count())
    }

    @Test
    fun sameKeyAcrossCategories() {
        val api = HomeApi(MemoryEntryStore())
        api.create("a", "shared", "1")
        api.create("b", "shared", "2")
        assertEquals(2, api.bulkDelete(BulkDeleteParams(keys = listOf("shared"))).deleted)
        assertEquals(0, api.count())
    }
}
