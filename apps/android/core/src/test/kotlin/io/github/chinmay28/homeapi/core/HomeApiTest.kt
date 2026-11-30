package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * internal/db/db_test.go, internal/db/compat_test.go, internal/models's
 * TestEntry_Validate and the id-or-key rules of internal/api, ported case
 * for case. Test names follow the Go ones.
 */
class HomeApiTest {
    private var clock = Instant.parse("2026-11-30T12:00:00.123456789Z")
    private fun tick(): Instant = clock.also { clock = clock.plusMillis(1) }
    private val api = HomeApi(MemoryEntryStore()) { tick() }

    @Test
    fun entryValidate() {
        assertNull(api.validate("watchlist", "AAPL", "Apple Inc."))
        assertEquals("key is required", api.validate("watchlist", "", ""))
        assertEquals("key must be 500 characters or less", api.validate("test", "x".repeat(501), ""))
        assertEquals("category must be 200 characters or less", api.validate("x".repeat(201), "test", ""))
        assertEquals("value must be 100000 characters or less", api.validate("", "test", "x".repeat(100_001)))
        assertNull(api.validate("", "test", ""))
        assertNull(api.validate("cat", "test", ""))
        // Go's len() counts bytes: 250 two-byte characters are 500 bytes, 251 are too many.
        assertNull(api.validate("", "é".repeat(250), ""))
        assertEquals("key must be 500 characters or less", api.validate("", "é".repeat(251), ""))
    }

    @Test
    fun createAndGetEntry() {
        val created = api.create("watchlist", "AAPL", "Apple Inc.")
        assertTrue(created.id != 0L)
        assertEquals("watchlist", created.category)
        val got = api.get(created.id)!!
        assertEquals("AAPL", got.key)
        assertEquals("Apple Inc.", got.value)
        assertEquals(created.createdAt, got.createdAt)
    }

    @Test
    fun createEntryDefaultCategory() {
        assertEquals("default", api.create("", "test", "val").category)
    }

    @Test
    fun createEntryDuplicateKeyConflict() {
        api.create("test", "key1", "v1")
        val e = assertThrows(ConflictException::class.java) { api.create("test", "key1", "v2") }
        assertEquals("Entry with category \"test\" and key \"key1\" already exists", e.message)
        // UNIQUE(category, key): the same key in another category is a different entry.
        api.create("other", "key1", "v3")
    }

    @Test
    fun createRejectsWhatValidateRejects() {
        assertThrows(ValidationException::class.java) { api.create("x", "", "v") }
    }

    @Test
    fun updateEntry() {
        val created = api.create("config", "temp", "72")
        val updated = api.update(created.id, value = "75")!!
        assertEquals("75", updated.value)
        assertEquals("config", updated.category)
        assertTrue(updated.updatedAt.isAfter(created.updatedAt))
        assertEquals(created.createdAt, api.get(created.id)!!.createdAt)
    }

    @Test
    fun updateEntryNotFound() {
        assertNull(api.update(999, value = "test"))
    }

    @Test
    fun updateIntoAnotherEntrysPlaceConflicts() {
        api.create("a", "k", "1")
        val b = api.create("b", "k", "2")
        assertThrows(ConflictException::class.java) { api.update(b.id, category = "a") }
        assertEquals("b", api.get(b.id)!!.category)
    }

    @Test
    fun deleteEntry() {
        val created = api.create("test", "del", "v")
        assertTrue(api.delete(created.id))
        assertNull(api.get(created.id))
        assertFalse(api.delete(999))
    }

    @Test
    fun idsAreNeverReused() {
        val a = api.create("t", "a", "")
        api.delete(a.id)
        assertTrue(api.create("t", "b", "").id > a.id)
    }

    @Test
    fun listEntries() {
        for (i in 0 until 5) api.create("cat1", "key" + ('A' + i), "val")
        for (i in 0 until 3) api.create("cat2", "key" + ('X' + i), "val")
        assertEquals(8, api.list(page = 1, perPage = 50).total)
        assertEquals(5, api.list(category = "cat1").total)
        assertEquals(1, api.list(search = "keyA").total)
        val paged = api.list(page = 1, perPage = 3)
        assertEquals(3, paged.entries.size)
        assertEquals(3, paged.totalPages)
        // Newest first.
        assertEquals("keyZ", api.list().entries.first().key)
    }

    @Test
    fun listClampsPageAndPerPageAsTheServerDoes() {
        api.create("", "a", "")
        val p = api.list(page = 0, perPage = 500)
        assertEquals(1, p.page)
        assertEquals(50, p.perPage)
        assertEquals(50, api.list(perPage = 0).perPage)
        assertEquals(200, api.list(perPage = 200).perPage)
        assertEquals(0, HomeApi(MemoryEntryStore()).list().totalPages)
    }

    @Test
    fun searchIsSqliteLike() {
        api.create("watchlist", "AAPL", "Apple Inc.")
        api.create("config", "apple_tv", "living room")
        api.create("notes", "100%", "done")
        assertEquals(2, api.list(search = "apple").total) // ASCII case folds
        assertEquals(2, api.list(search = "a_p").total) // _ is any one character
        assertEquals(3, api.list(search = "%").total) // % is any run, as on the server
        assertEquals(1, api.list(search = "ROOM").total) // the value is searched too
    }

    @Test
    fun listCategories() {
        api.create("alpha", "k1", "v")
        api.create("alpha", "k2", "v")
        api.create("beta", "k1", "v")
        assertEquals(listOf(CategoryInfo("alpha", 2), CategoryInfo("beta", 1)), api.categories())
    }

    @Test
    fun categoriesSortAsSqliteBinary() {
        for (c in listOf("beta", "Zed", "alpha", "Ärger")) api.create(c, "k", "v")
        // Upper case before lower case, and non-ASCII after both.
        assertEquals(listOf("Zed", "alpha", "beta", "Ärger"), api.categories().map { it.name })
    }

    @Test
    fun valuesStoredAsPlainText() {
        val values = listOf("San Jose", """{"lat": 37.3, "lon": -121.9}""", """["a","b","c"]""", "72", "true", "", "  hello  ", "{\n    \"a\": 1\n}")
        values.forEachIndexed { i, v -> api.create("test", "k$i", v) }
        values.forEachIndexed { i, v -> assertEquals(v, api.byKey("k$i")!!.value) }
    }

    @Test
    fun getEntryNotFound() {
        assertNull(api.get(999))
    }

    // --- /api/entries/:id_or_key (handlers_test.go, compat_test.go) ---

    @Test
    fun resolveNumericSegmentsAsIdsAndAnythingElseAsKeys() {
        val city = api.create("default", "city", "Sunnyvale")
        val numeric = api.create("default", "42", "a key made of digits")
        assertEquals(city, api.resolve(city.id.toString()))
        assertEquals(city, api.resolve("city"))
        // "42" is an id, and there is no entry 42: the key "42" is not found this way.
        assertNull(api.resolve("42"))
        assertEquals(numeric, api.byKey("42"))
        assertEquals(city, api.resolve("+${city.id}"))
        assertNull(api.resolve(""))
        assertNull(api.resolve("nope"))
    }

    @Test
    fun keyLookupFindsTheOldestEntryWithThatKey() {
        val first = api.create("a", "shared", "1")
        api.create("b", "shared", "2")
        assertEquals(first.id, api.byKey("shared")!!.id)
        assertNotNull(api.resolve("shared"))
    }
}
