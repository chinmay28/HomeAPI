package io.github.chinmay28.homeapi.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

/**
 * internal/db/db.go's statements. An optional filter is written as
 * `(:x = '' OR …)` where db.go adds the clause only when it is set — the same
 * rows either way, and LIKE is SQLite's in both.
 */
@Dao
interface EntryDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insert(row: EntryRow): Long

    @Update(onConflict = OnConflictStrategy.ABORT)
    fun update(row: EntryRow): Int

    @Query("SELECT * FROM entries WHERE id = :id")
    fun byId(id: Long): EntryRow?

    @Query("SELECT * FROM entries WHERE key = :key ORDER BY id LIMIT 1")
    fun byKey(key: String): EntryRow?

    @Query("SELECT * FROM entries WHERE category = :category AND key = :key")
    fun byCategoryKey(category: String, key: String): EntryRow?

    @Query(
        "SELECT COUNT(*) FROM entries WHERE (:category = '' OR category = :category) " +
            "AND (:search = '' OR key LIKE '%' || :search || '%' OR value LIKE '%' || :search || '%')",
    )
    fun count(category: String, search: String): Int

    @Query(
        "SELECT * FROM entries WHERE (:category = '' OR category = :category) " +
            "AND (:search = '' OR key LIKE '%' || :search || '%' OR value LIKE '%' || :search || '%') " +
            "ORDER BY updated_at DESC, id DESC LIMIT :limit OFFSET :offset",
    )
    fun page(category: String, search: String, limit: Int, offset: Int): List<EntryRow>

    @Query("SELECT category, COUNT(*) AS count FROM entries GROUP BY category ORDER BY category")
    fun categories(): List<CategoryRow>

    @Query("SELECT * FROM entries ORDER BY category, key")
    fun all(): List<EntryRow>

    @Query(
        "SELECT id, category, key FROM entries WHERE (:category = '' OR category = :category) " +
            "AND (:search = '' OR key LIKE '%' || :search || '%' OR value LIKE '%' || :search || '%') " +
            "AND (:anyListed = 0 OR key IN (:keys) OR id IN (:ids)) ORDER BY id",
    )
    fun match(category: String, search: String, anyListed: Boolean, keys: List<String>, ids: List<Long>): List<MatchRow>

    @Query("DELETE FROM entries WHERE id IN (:ids)")
    fun delete(ids: List<Long>): Int

    @Query("SELECT COUNT(*) FROM entries")
    fun size(): Int
}
