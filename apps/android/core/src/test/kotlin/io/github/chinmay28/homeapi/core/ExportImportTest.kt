package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * The export file and import, which are how data moves between the phone and
 * a server. Ported from internal/db/db_test.go (TestExportAll,
 * TestImportEntries_*), internal/api/handlers_test.go (TestExportData,
 * TestImportData*), tests/integration's TestExportImportRoundTrip and
 * tests/e2e/compat_test.go (TestOldExportFormatImport,
 * TestExportFormatStability, TestExportImportRoundTripPreservesValues), with
 * their fixtures; and against internal/db/testdata/mattn-go-sqlite3.json, a
 * real server's export.
 */
class ExportImportTest {
    private val start = Instant.parse("2026-11-30T12:00:00Z")
    private var clock = start
    private val api = HomeApi(MemoryEntryStore()) { clock.also { clock = clock.plusNanos(1_500) } }

    private fun importText(text: String, mode: ImportMode = ImportMode.MERGE) = api.import(ImportFile.parse(text), mode)

    @Test
    fun exportAll() {
        api.create("a", "k1", "v1")
        api.create("b", "k2", "v2")
        val export = api.export()
        assertEquals(2, export.entries.size)
        assertEquals("1", export.version)
    }

    @Test
    fun importEntriesMerge() {
        api.create("test", "existing", "old")
        val r = api.import(listOf(ImportEntry("test", "existing", "new"), ImportEntry("test", "new_key", "new_val")), ImportMode.MERGE)
        assertEquals(ImportResult(imported = 1, skipped = 1), r)
        assertEquals("old", api.byKey("existing")!!.value)
    }

    @Test
    fun importEntriesReplace() {
        val before = api.create("test", "existing", "old")
        val r = api.import(listOf(ImportEntry("test", "existing", "new"), ImportEntry("test", "new_key", "new_val")), ImportMode.REPLACE)
        assertEquals(ImportResult(imported = 2), r)
        val after = api.byKey("existing")!!
        assertEquals("new", after.value)
        // ON CONFLICT DO UPDATE: the same row, its creation time kept.
        assertEquals(before.id, after.id)
        assertEquals(before.createdAt, after.createdAt)
    }

    @Test
    fun importEntriesInvalidKey() {
        val r = api.import(listOf(ImportEntry("test", "", "no key"), ImportEntry("test", "valid", "ok")), ImportMode.MERGE)
        assertEquals(1, r.errors)
        assertEquals(1, r.imported)
    }

    @Test
    fun importDataRejectsWhatTheServerRejects() {
        assertThrows(ValidationException::class.java) { ImportFile.parse("invalid") }
        assertEquals("No entries to import", assertThrows(ValidationException::class.java) { importText("""{"entries":[]}""") }.message)
        // A value that is not a string fails the server's decoding of the whole body.
        assertEquals(ImportFile.INVALID, assertThrows(ValidationException::class.java) { ImportFile.parse("""{"entries":[{"key":"k","value":{"a":1}}]}""") }.message)
        assertThrows(ValidationException::class.java) { ImportFile.parse("""{"entries":[{"key":"k","id":1.5}]}""") }
        assertThrows(ValidationException::class.java) { ImportFile.parse("""{"entries":[{"key":"k","created_at":"yesterday"}]}""") }
        assertThrows(ValidationException::class.java) { ImportFile.parse("""{"version":"1"}""") }
        assertEquals(0, api.list().total)
    }

    @Test
    fun importReadsWhatTheWebGuiSends() {
        // A bare array, as the web GUI also accepts; missing and null fields are empty.
        val entries = ImportFile.parse("""[{"key":"a","value":"1"},{"Key":"b","category":null},{"key":"c","extra":true}]""")
        assertEquals(listOf(ImportEntry("", "a", "1"), ImportEntry("", "b", ""), ImportEntry("", "c", "")), entries)
        assertEquals(ImportResult(imported = 3), api.import(entries, ImportMode.MERGE))
        assertEquals("default", api.byKey("a")!!.category)
    }

    @Test
    fun importReplaceOverwrites() {
        api.create("config", "temp", "72")
        val r = api.import(listOf(ImportEntry("config", "temp", "68"), ImportEntry("config", "humidity", "45")), ImportMode.REPLACE)
        assertEquals(2, r.imported)
        assertEquals(listOf("68"), api.list(search = "temp").entries.map { it.value })
    }

    /** TestOldExportFormatImport: this must never break. */
    @Test
    fun oldExportFormatImport() {
        val oldExport = """{
            "version": "1",
            "exported_at": "2024-01-01T00:00:00Z",
            "entries": [
                {"category": "watchlist", "key": "AAPL", "value": "Apple Inc."},
                {"category": "config",    "key": "temp", "value": "72"},
                {"category": "notes",     "key": "todo", "value": "buy groceries"}
            ]
        }"""
        val r = importText(oldExport)
        assertEquals(3, r.imported)
        assertEquals(0, r.errors)
        assertEquals("Apple Inc.", api.resolve("AAPL")!!.value)
    }

    /** TestExportFormatStability. */
    @Test
    fun exportFormatStability() {
        api.create("test", "k1", "hello")
        val raw = Json.parse(api.export().write()) as Json.Obj
        assertEquals(listOf("version", "exported_at", "entries"), raw.members.map { it.first })
        assertEquals(Json.Str("1"), raw["version"])
        assertEquals(Json.Str("2026-11-30T12:00:00Z"), raw["exported_at"])
        val entries = (raw["entries"] as Json.Arr).items
        assertEquals(1, entries.size)
        val e = entries[0] as Json.Obj
        assertEquals(listOf("id", "category", "key", "value", "created_at", "updated_at"), e.members.map { it.first })
        // A plain JSON string, never the API's {"data": …} envelope.
        assertEquals(Json.Str("hello"), e["value"])
        assertEquals(Json.Str("2026-11-30T12:00:00Z"), e["created_at"])
    }

    @Test
    fun exportIsWhatTheWebGuiSaves() {
        api.create("test", "k1", "{\n  \"a\": 1\n}")
        assertEquals(
            """
            {
              "version": "1",
              "exported_at": "2026-11-30T12:00:00Z",
              "entries": [
                {
                  "id": 1,
                  "category": "test",
                  "key": "k1",
                  "value": "{\n  \"a\": 1\n}",
                  "created_at": "2026-11-30T12:00:00Z",
                  "updated_at": "2026-11-30T12:00:00Z"
                }
              ]
            }
            """.trimIndent(),
            api.export().write(),
        )
        assertEquals("homeapi-export-2026-11-30.json", api.export().fileName())
    }

    /** TestExportImportRoundTripPreservesValues, and the integration round trip. */
    @Test
    fun exportImportRoundTripPreservesValues() {
        val values = mapOf("plain" to "hello", "jsonobj" to """{"x":1,"y":"two"}""", "arr" to """["a","b","c"]""", "empty" to "", "pretty" to "{\n    \"x\": 1\n}")
        for ((k, v) in values) api.create("test", k, v)
        val file = api.export().write()
        for (e in api.export().entries) api.delete(e.id)
        assertEquals(0, api.list().total)

        assertEquals(values.size, importText(file).imported)
        for ((k, v) in values) assertEquals(k, v, api.resolve(k)!!.value)
        assertTrue(EntryValue.isJson(api.resolve("jsonobj")!!.value))
    }

    /**
     * A real server's export (the fixture the server's driver tests pin)
     * imports onto the phone, and the phone's export of it carries the same
     * entries, in the same order, with the same values.
     */
    @Test
    fun aServersExportMovesToThePhoneAndBack() {
        val fixture = Fixtures.mattn() ?: return
        val serverEntries = (fixture["export"] as Json.Arr).items.map { it as Json.Obj }
        val file = Json.Obj(listOf("version" to Json.Str("1"), "exported_at" to Json.Str("2026-11-16T22:25:00Z"), "entries" to Json.Arr(serverEntries))).pretty()

        assertEquals(ImportResult(imported = 4), importText(file))
        val back = (Json.parse(api.export().write()) as Json.Obj)["entries"] as Json.Arr
        fun summary(items: List<Json>) = items.map { it as Json.Obj; listOf(it["category"], it["key"], it["value"]) }
        assertEquals(summary(serverEntries), summary(back.items))

        // Importing it again changes nothing in merge mode.
        assertEquals(ImportResult(skipped = 4), importText(file))
    }
}
