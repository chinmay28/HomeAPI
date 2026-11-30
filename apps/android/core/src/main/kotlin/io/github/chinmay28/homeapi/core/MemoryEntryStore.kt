package io.github.chinmay28.homeapi.core

import java.time.Instant

/**
 * [EntryStore] without a database: the contract the app's Room store keeps,
 * written out in Kotlin, so [HomeApi] and the server's ported tests run on
 * any JVM. Its LIKE, sort order and uniqueness are SQLite's (see [SqlLike]).
 */
class MemoryEntryStore : EntryStore {
    private val rows = LinkedHashMap<Long, Entry>()
    private var lastId = 0L

    override fun <T> transaction(block: () -> T): T {
        val saved = LinkedHashMap(rows)
        val savedId = lastId
        return try {
            block()
        } catch (e: Throwable) {
            rows.clear(); rows.putAll(saved); lastId = savedId
            throw e
        }
    }

    override fun insert(category: String, key: String, value: String, createdAt: Instant, updatedAt: Instant): Long {
        if (byCategoryKey(category, key) != null) throw UniqueViolation()
        val id = ++lastId
        rows[id] = Entry(id, category, key, value, createdAt, updatedAt)
        return id
    }

    override fun insertWithId(e: Entry) {
        if (rows.containsKey(e.id) || byCategoryKey(e.category, e.key) != null) throw UniqueViolation()
        rows[e.id] = e
        if (e.id > lastId) lastId = e.id
    }

    override fun update(e: Entry) {
        val clash = byCategoryKey(e.category, e.key)
        if (clash != null && clash.id != e.id) throw UniqueViolation()
        val old = rows[e.id] ?: return
        rows[e.id] = e.copy(createdAt = old.createdAt)
    }

    override fun byId(id: Long): Entry? = rows[id]

    override fun byKey(key: String): Entry? = rows.values.filter { it.key == key }.minByOrNull { it.id }

    override fun byCategoryKey(category: String, key: String): Entry? =
        rows.values.firstOrNull { it.category == category && it.key == key }

    private fun matches(e: Entry, f: EntryFilter): Boolean =
        (f.category.isEmpty() || e.category == f.category) &&
            (f.search.isEmpty() || SqlLike.contains(e.key, f.search) || SqlLike.contains(e.value, f.search))

    override fun count(filter: EntryFilter): Int = rows.values.count { matches(it, filter) }

    override fun page(filter: EntryFilter, limit: Int, offset: Int): List<Entry> =
        rows.values.filter { matches(it, filter) }
            .sortedWith(compareByDescending<Entry> { it.updatedAt }.thenByDescending { it.id })
            .drop(offset).take(limit)

    override fun categories(): List<CategoryInfo> =
        rows.values.groupingBy { it.category }.eachCount()
            .map { (k, v) -> CategoryInfo(k, v) }
            .sortedWith { a, b -> SqlLike.binaryCompare(a.name, b.name) }

    override fun all(): List<Entry> =
        rows.values.sortedWith { a, b ->
            SqlLike.binaryCompare(a.category, b.category).takeIf { it != 0 } ?: SqlLike.binaryCompare(a.key, b.key)
        }

    override fun match(filter: EntryFilter, keys: List<String>, ids: List<Long>): List<DeletedEntry> =
        rows.values.filter { e ->
            matches(e, filter) && (keys.isEmpty() && ids.isEmpty() || e.key in keys || e.id in ids)
        }.sortedBy { it.id }.map { DeletedEntry(it.id, it.category, it.key) }

    override fun delete(ids: List<Long>): Int = ids.distinct().count { rows.remove(it) != null }
}

/** SQLite's text semantics, for [MemoryEntryStore]. */
object SqlLike {
    /** `haystack LIKE '%' || needle || '%'`. */
    fun contains(haystack: String, needle: String): Boolean = like(haystack, "%$needle%")

    /**
     * SQLite's LIKE with no ESCAPE: `%` is any run of characters, `_` any one
     * character, and letters match ignoring case for ASCII only — so "apple"
     * finds "Apple Inc." but "é" does not find "É".
     */
    fun like(text: String, pattern: String): Boolean {
        val t = text.codePoints().toArray()
        val p = pattern.codePoints().toArray()
        // matches[j] = p[0 until i] matches t[0 until j]
        var prev = BooleanArray(t.size + 1).also { it[0] = true }
        for (i in p.indices) {
            val cur = BooleanArray(t.size + 1)
            when (p[i]) {
                '%'.code -> {
                    var any = false
                    for (j in 0..t.size) {
                        any = any || prev[j]
                        cur[j] = any
                    }
                }
                '_'.code -> for (j in 1..t.size) cur[j] = prev[j - 1]
                else -> for (j in 1..t.size) cur[j] = prev[j - 1] && fold(t[j - 1]) == fold(p[i])
            }
            prev = cur
        }
        return prev[t.size]
    }

    private fun fold(c: Int): Int = if (c in 'A'.code..'Z'.code) c + 32 else c

    /** SQLite's BINARY collation: memcmp of the UTF-8 bytes. */
    fun binaryCompare(a: String, b: String): Int {
        val x = a.toByteArray(Charsets.UTF_8)
        val y = b.toByteArray(Charsets.UTF_8)
        for (i in 0 until minOf(x.size, y.size)) {
            val d = (x[i].toInt() and 0xff) - (y[i].toInt() and 0xff)
            if (d != 0) return d
        }
        return x.size - y.size
    }
}
