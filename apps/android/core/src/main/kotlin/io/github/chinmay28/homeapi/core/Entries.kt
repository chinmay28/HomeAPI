package io.github.chinmay28.homeapi.core

import java.time.Instant

/** One entry: internal/models.Entry. [value] is the stored text, byte for byte. */
data class Entry(
    val id: Long,
    val category: String,
    val key: String,
    val value: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** internal/models.CategoryInfo. */
data class CategoryInfo(val name: String, val count: Int)

/** internal/models.PaginatedEntries. */
data class EntryPage(
    val entries: List<Entry>,
    val total: Int,
    val page: Int,
    val perPage: Int,
    val totalPages: Int,
)

/** The optional narrowing every list, count and bulk delete shares. */
data class EntryFilter(val category: String = "", val search: String = "")

/** internal/models.BulkDeleteParams. */
data class BulkDeleteParams(
    val keys: List<String> = emptyList(),
    val ids: List<Long> = emptyList(),
    val category: String = "",
    val search: String = "",
    val all: Boolean = false,
    val dryRun: Boolean = false,
) {
    /** At least one selector, so a bulk delete cannot empty the store by accident. */
    val hasSelector: Boolean get() = keys.isNotEmpty() || ids.isNotEmpty() || category.isNotEmpty() || search.isNotEmpty()
}

/** internal/models.DeletedEntry. */
data class DeletedEntry(val id: Long, val category: String, val key: String)

/** internal/models.BulkDeleteResult. */
data class BulkDeleteResult(val deleted: Int, val matched: Int, val dryRun: Boolean, val entries: List<DeletedEntry>)

/** internal/models.ImportResult. */
data class ImportResult(val imported: Int = 0, val skipped: Int = 0, val errors: Int = 0)

enum class ImportMode(val wire: String) {
    /** Skip entries whose (category, key) already exists. */
    MERGE("merge"),

    /** Overwrite the value of entries whose (category, key) already exists. */
    REPLACE("replace"),
}

/** Something the person asked for that HomeAPI refuses: the server's 400. */
class ValidationException(message: String) : Exception(message)

/** The (category, key) pair is taken: the server's 409. */
class ConflictException(message: String) : Exception(message)

/** Thrown by an [EntryStore] when a write would break UNIQUE(category, key). */
class UniqueViolation : Exception("UNIQUE constraint failed: entries.category, entries.key")

/**
 * The table, and only the table: internal/db's SQL, one method a statement.
 * The rules are [HomeApi]'s; an implementation stores and finds rows.
 *
 * The app's is Room over SQLite with db.go's own statements, so LIKE, the
 * sort orders and the unique constraint are SQLite's, exactly as on the
 * server. [MemoryEntryStore] is the same contract without a database, for the
 * JVM tests.
 */
interface EntryStore {
    /** Runs [block] atomically: everything it wrote, or nothing. */
    fun <T> transaction(block: () -> T): T

    /** INSERT; returns the new id (AUTOINCREMENT: never reused). */
    fun insert(category: String, key: String, value: String, createdAt: Instant, updatedAt: Instant): Long

    /** INSERT keeping [e]'s id — for carrying an existing database over. */
    fun insertWithId(e: Entry)

    /** UPDATE every column but id and created_at. */
    fun update(e: Entry)

    fun byId(id: Long): Entry?

    /** `WHERE key = ?`: the lowest id with that key, in any category. */
    fun byKey(key: String): Entry?

    fun byCategoryKey(category: String, key: String): Entry?

    fun count(filter: EntryFilter): Int

    /** `ORDER BY updated_at DESC LIMIT ? OFFSET ?`. */
    fun page(filter: EntryFilter, limit: Int, offset: Int): List<Entry>

    /** `GROUP BY category ORDER BY category`. */
    fun categories(): List<CategoryInfo>

    /** `ORDER BY category, key`. */
    fun all(): List<Entry>

    /** The bulk-delete match, `ORDER BY id`: [filter], then keys OR ids when either is given. */
    fun match(filter: EntryFilter, keys: List<String>, ids: List<Long>): List<DeletedEntry>

    /** DELETE by id; how many rows went. */
    fun delete(ids: List<Long>): Int
}

/**
 * HomeAPI's data rules, ported from the server (internal/db/db.go,
 * internal/api/handlers.go, internal/models/entry.go) so the phone behaves as
 * `homeapi` does. JUnit ports of the server's own tests hold it there.
 */
class HomeApi(private val store: EntryStore, private val now: () -> Instant = { Instant.now() }) {

    /** models.Entry.Validate — lengths in bytes, as Go's len() counts them. */
    fun validate(category: String, key: String, value: String): String? = when {
        key.isEmpty() -> "key is required"
        key.utf8Length() > 500 -> "key must be 500 characters or less"
        category.utf8Length() > 200 -> "category must be 200 characters or less"
        value.utf8Length() > 100_000 -> "value must be 100000 characters or less"
        else -> null
    }

    /** POST /api/entries. An empty category is filed under "default". */
    fun create(category: String, key: String, value: String): Entry {
        validate(category, key, value)?.let { throw ValidationException(it) }
        val cat = category.ifEmpty { DEFAULT_CATEGORY }
        val t = now()
        val id = try {
            store.insert(cat, key, value, t, t)
        } catch (_: UniqueViolation) {
            throw ConflictException("Entry with category ${goQuote(cat)} and key ${goQuote(key)} already exists")
        }
        return Entry(id, cat, key, value, t, t)
    }

    fun get(id: Long): Entry? = store.byId(id)

    fun byKey(key: String): Entry? = store.byKey(key)

    /**
     * `/api/entries/:id_or_key`: a segment that parses as an integer is an id
     * and only an id (an entry whose key is "42" is not found by "42");
     * anything else is a key.
     */
    fun resolve(idOrKey: String): Entry? {
        if (idOrKey.isEmpty()) return null
        val id = goParseInt(idOrKey)
        return if (id != null) store.byId(id) else store.byKey(idOrKey)
    }

    /**
     * PUT /api/entries/:id: only the fields given change, and — as on the
     * server — none of them is validated here; forms check before calling.
     */
    fun update(id: Long, category: String? = null, key: String? = null, value: String? = null): Entry? {
        val existing = store.byId(id) ?: return null
        val next = existing.copy(
            category = category ?: existing.category,
            key = key ?: existing.key,
            value = value ?: existing.value,
            updatedAt = now(),
        )
        try {
            store.update(next)
        } catch (_: UniqueViolation) {
            throw ConflictException("An entry with that category and key already exists")
        }
        return next
    }

    fun delete(id: Long): Boolean = store.delete(listOf(id)) > 0

    /** GET /api/entries: page < 1 is 1, per page outside 1–200 is 50. */
    fun list(category: String = "", search: String = "", page: Int = 1, perPage: Int = 50): EntryPage {
        val p = if (page < 1) 1 else page
        val pp = if (perPage < 1 || perPage > 200) 50 else perPage
        val filter = EntryFilter(category, search)
        val total = store.count(filter)
        val entries = store.page(filter, pp, (p - 1) * pp)
        val pages = (total + pp - 1) / pp
        return EntryPage(entries, total, p, pp, pages)
    }

    fun categories(): List<CategoryInfo> = store.categories()

    /** DELETE /api/entries. */
    fun bulkDelete(params: BulkDeleteParams): BulkDeleteResult {
        if (!params.hasSelector && !params.all) {
            throw ValidationException("Bulk delete requires at least one of key, id, category or search; pass all=true to delete every entry")
        }
        return store.transaction {
            val matched = store.match(EntryFilter(params.category, params.search), params.keys, params.ids)
            if (params.dryRun || matched.isEmpty()) {
                BulkDeleteResult(0, matched.size, params.dryRun, matched)
            } else {
                // By the ids just matched, so the two statements cannot drift.
                val n = store.delete(matched.map { it.id })
                BulkDeleteResult(n, matched.size, false, matched)
            }
        }
    }

    /** GET /api/export: every entry, by category then key. */
    fun export(): ExportData = ExportData(ExportData.VERSION, GoTime.rfc3339(now()), store.all())

    /**
     * POST /api/import (db.ImportEntries): an entry without a key is an
     * error; merge skips a (category, key) that exists, replace overwrites its
     * value. Ids and timestamps in the file are not kept: an imported entry
     * is created and updated now, exactly as on the server.
     */
    fun import(entries: List<ImportEntry>, mode: ImportMode): ImportResult {
        if (entries.isEmpty()) throw ValidationException("No entries to import")
        var imported = 0
        var skipped = 0
        var errors = 0
        store.transaction {
            for (e in entries) {
                if (e.key.isEmpty()) { errors++; continue }
                val cat = e.category.ifEmpty { DEFAULT_CATEGORY }
                val t = now()
                val existing = store.byCategoryKey(cat, e.key)
                try {
                    when {
                        existing == null -> { store.insert(cat, e.key, e.value, t, t); imported++ }
                        mode == ImportMode.REPLACE -> { store.update(existing.copy(value = e.value, updatedAt = t)); imported++ }
                        else -> skipped++
                    }
                } catch (_: UniqueViolation) {
                    errors++
                }
            }
        }
        return ImportResult(imported, skipped, errors)
    }

    companion object {
        const val DEFAULT_CATEGORY = "default"

        private fun String.utf8Length(): Int = toByteArray(Charsets.UTF_8).size

        /** strconv.ParseInt(s, 10, 64): an optional sign, then decimal digits only. */
        fun goParseInt(s: String): Long? {
            if (!Regex("^[+-]?[0-9]+$").matches(s)) return null
            return s.toLongOrNull()
        }

        /** Go's %q, for the conflict message. */
        private fun goQuote(s: String): String = Json.quote(s)
    }
}
