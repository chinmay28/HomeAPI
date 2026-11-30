package io.github.chinmay28.homeapi.core

import java.time.Instant

/**
 * Carrying over the database of the app's old full-stack mode, which ran the
 * `homeapi` server on the phone and kept its data in the server's own SQLite
 * file (files/homeapi/homeapi.db). That mode is gone; its data must not be.
 *
 * On the first start of the native mode the rows are copied into the phone's
 * database as they are — ids, categories, keys, values byte for byte, and
 * both timestamps — and the old file is left where it was, never deleted.
 */
object LegacyImport {
    /** One row of the server's `entries` table, its times as the cells hold them. */
    data class Row(val id: Long, val category: String, val key: String, val value: String, val createdAt: String?, val updatedAt: String?)

    /** Copy only once, only when there is a file, and never over data the native mode already holds. */
    fun shouldRun(alreadyDone: Boolean, legacyExists: Boolean, nativeEmpty: Boolean): Boolean =
        !alreadyDone && legacyExists && nativeEmpty

    /** The rows as entries. A cell that is not a time the server wrote becomes [fallback]. */
    fun entries(rows: List<Row>, fallback: Instant): List<Entry> = rows.map { r ->
        val created = r.createdAt?.let(GoTime::parseSqlite) ?: fallback
        val updated = r.updatedAt?.let(GoTime::parseSqlite) ?: created
        Entry(r.id, r.category, r.key, r.value, created, updated)
    }

    /** Copies [rows] into [store] in one transaction; how many were copied. */
    fun copy(store: EntryStore, rows: List<Row>, fallback: Instant): Int = store.transaction {
        var n = 0
        for (e in entries(rows, fallback)) {
            try {
                store.insertWithId(e)
                n++
            } catch (_: UniqueViolation) {
                // The server's own UNIQUE(category, key) makes this impossible; skip rather than fail.
            }
        }
        n
    }
}
