package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class GoTimeTest {
    @Test
    fun rfc3339NanoAsEncodingJsonWritesIt() {
        assertEquals("2026-11-16T22:24:58Z", GoTime.rfc3339Nano(Instant.parse("2026-11-16T22:24:58Z")))
        assertEquals("2026-11-16T22:24:58.276840505Z", GoTime.rfc3339Nano(Instant.parse("2026-11-16T22:24:58.276840505Z")))
        assertEquals("2026-11-16T22:24:58.12Z", GoTime.rfc3339Nano(Instant.parse("2026-11-16T22:24:58.120Z")))
        assertEquals("2026-11-16T22:24:58Z", GoTime.rfc3339(Instant.parse("2026-11-16T22:24:58.999Z")))
    }

    @Test
    fun readsRfc3339AsGoDoes() {
        assertEquals(Instant.parse("2024-01-01T00:00:00Z"), GoTime.parseRfc3339("2024-01-01T00:00:00Z"))
        assertEquals(Instant.parse("2024-01-01T07:00:00Z"), GoTime.parseRfc3339("2024-01-01T00:00:00.000-07:00"))
        assertNull(GoTime.parseRfc3339("yesterday"))
        assertNull(GoTime.parseRfc3339("2024-01-01"))
    }

    /**
     * internal/db/testdata/mattn-go-sqlite3.json: `raw` is what a server's
     * database holds, `export` what the server made of it. Reading the raw
     * cells must give the server's own timestamps, nanoseconds included.
     */
    @Test
    fun readsTheServersDatabaseCellsAsTheServerDoes() {
        val fixture = Fixtures.mattn() ?: return
        val export = ((fixture["export"] as Json.Arr).items).associateBy { ((it as Json.Obj)["id"] as Json.Num).text.toLong() }
        val raw = (fixture["raw"] as Json.Arr).items
        assertEquals(4, raw.size)
        for (r in raw) {
            r as Json.Obj
            val id = (r["ID"] as Json.Num).text.toLong()
            val want = export.getValue(id) as Json.Obj
            assertEquals((want["created_at"] as Json.Str).value, GoTime.rfc3339Nano(GoTime.parseSqlite((r["Created"] as Json.Str).value)!!))
            assertEquals((want["updated_at"] as Json.Str).value, GoTime.rfc3339Nano(GoTime.parseSqlite((r["Updated"] as Json.Str).value)!!))
        }
        assertEquals(Instant.parse("2026-11-16T05:24:58Z"), GoTime.parseSqlite("2026-11-15 22:24:58-07:00"))
        assertNull(GoTime.parseSqlite("not a time"))
    }
}
