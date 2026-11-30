package io.github.chinmay28.homeapi.data

import android.database.sqlite.SQLiteConstraintException
import io.github.chinmay28.homeapi.core.CategoryInfo
import io.github.chinmay28.homeapi.core.DeletedEntry
import io.github.chinmay28.homeapi.core.Entry
import io.github.chinmay28.homeapi.core.EntryFilter
import io.github.chinmay28.homeapi.core.EntryStore
import io.github.chinmay28.homeapi.core.UniqueViolation
import java.time.Instant

/** [EntryStore] on Room: the statements in [EntryDao], nothing decided here. */
class RoomEntryStore(private val db: HomeApiDatabase) : EntryStore {
    private val dao = db.entries()

    override fun <T> transaction(block: () -> T): T = db.runInTransaction(java.util.concurrent.Callable { block() })

    override fun insert(category: String, key: String, value: String, createdAt: Instant, updatedAt: Instant): Long = unique {
        dao.insert(EntryRow(0, category, key, value, EntryRow.nanos(createdAt), EntryRow.nanos(updatedAt)))
    }

    override fun insertWithId(e: Entry) {
        unique { dao.insert(EntryRow.of(e)) }
    }

    override fun update(e: Entry) {
        val old = dao.byId(e.id) ?: return
        unique { dao.update(EntryRow.of(e).copy(createdAt = old.createdAt)) }
    }

    override fun byId(id: Long): Entry? = dao.byId(id)?.toEntry()
    override fun byKey(key: String): Entry? = dao.byKey(key)?.toEntry()
    override fun byCategoryKey(category: String, key: String): Entry? = dao.byCategoryKey(category, key)?.toEntry()
    override fun count(filter: EntryFilter): Int = dao.count(filter.category, filter.search)
    override fun page(filter: EntryFilter, limit: Int, offset: Int): List<Entry> =
        dao.page(filter.category, filter.search, limit, offset).map { it.toEntry() }

    override fun categories(): List<CategoryInfo> = dao.categories().map { CategoryInfo(it.category, it.count) }
    override fun all(): List<Entry> = dao.all().map { it.toEntry() }

    override fun match(filter: EntryFilter, keys: List<String>, ids: List<Long>): List<DeletedEntry> =
        dao.match(filter.category, filter.search, keys.isNotEmpty() || ids.isNotEmpty(), keys, ids)
            .map { DeletedEntry(it.id, it.category, it.key) }

    override fun delete(ids: List<Long>): Int =
        // SQLite's limit on bound variables is 999 on older Androids.
        ids.distinct().chunked(900).sumOf { dao.delete(it) }

    private fun <T> unique(block: () -> T): T = try {
        block()
    } catch (_: SQLiteConstraintException) {
        throw UniqueViolation()
    }
}
