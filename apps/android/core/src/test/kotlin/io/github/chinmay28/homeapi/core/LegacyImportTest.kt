package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class LegacyImportTest {
    private val now = Instant.parse("2026-11-30T12:00:00Z")

    @Test
    fun runsOnceOnlyIntoAnEmptyPhone() {
        assertTrue(LegacyImport.shouldRun(alreadyDone = false, legacyExists = true, nativeEmpty = true))
        assertFalse(LegacyImport.shouldRun(alreadyDone = true, legacyExists = true, nativeEmpty = true))
        assertFalse(LegacyImport.shouldRun(alreadyDone = false, legacyExists = false, nativeEmpty = true))
        assertFalse(LegacyImport.shouldRun(alreadyDone = false, legacyExists = true, nativeEmpty = false))
    }

    /**
     * internal/db/testdata/mattn-go-sqlite3.json's `raw` cells and `export`:
     * the rows the server's database holds come over with the ids and
     * timestamps the server itself reports for them.
     */
    @Test
    fun copiesAServersDatabaseAsTheServerReadsIt() {
        val fixture = Fixtures.mattn() ?: return
        val export = (fixture["export"] as Json.Arr).items.map { it as Json.Obj }
        val raw = (fixture["raw"] as Json.Arr).items.map { it as Json.Obj }.associateBy { (it["ID"] as Json.Num).text.toLong() }
        val rows = export.map {
            val id = (it["id"] as Json.Num).text.toLong()
            LegacyImport.Row(
                id, (it["category"] as Json.Str).value, (it["key"] as Json.Str).value, (it["value"] as Json.Str).value,
                (raw.getValue(id)["Created"] as Json.Str).value, (raw.getValue(id)["Updated"] as Json.Str).value,
            )
        }
        val store = MemoryEntryStore()
        assertEquals(4, LegacyImport.copy(store, rows, now))
        val api = HomeApi(store) { now }
        val exported = (Json.parse(api.export().write()) as Json.Obj)["entries"] as Json.Arr
        assertEquals(Json.Arr(export).compact(), exported.compact())
        // The next id continues after the copied ones.
        assertEquals(5, api.create("", "fresh", "").id)
    }

    @Test
    fun anUnreadableTimeBecomesNow() {
        val e = LegacyImport.entries(listOf(LegacyImport.Row(1, "c", "k", "v", "garbage", null)), now).single()
        assertEquals(now, e.createdAt)
        assertEquals(now, e.updatedAt)
    }
}
