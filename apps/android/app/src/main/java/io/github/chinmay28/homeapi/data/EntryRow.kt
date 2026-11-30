package io.github.chinmay28.homeapi.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.chinmay28.homeapi.core.Entry
import java.time.Instant

/**
 * The phone's `entries` table: the server's schema (internal/db/db.go) —
 * AUTOINCREMENT ids, UNIQUE(category, key), the same indexes — with the two
 * timestamps kept as nanoseconds since the epoch, so the server's
 * nanosecond times survive a trip through the phone.
 */
@Entity(
    tableName = "entries",
    indices = [
        Index(value = ["category", "key"], unique = true),
        Index(value = ["category"]),
        Index(value = ["key"]),
    ],
)
data class EntryRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(defaultValue = "default") val category: String,
    val key: String,
    @ColumnInfo(defaultValue = "") val value: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
) {
    fun toEntry() = Entry(id, category, key, value, instant(createdAt), instant(updatedAt))

    companion object {
        fun of(e: Entry) = EntryRow(e.id, e.category, e.key, e.value, nanos(e.createdAt), nanos(e.updatedAt))

        fun nanos(t: Instant): Long = Math.addExact(Math.multiplyExact(t.epochSecond, 1_000_000_000L), t.nano.toLong())
        fun instant(n: Long): Instant = Instant.ofEpochSecond(Math.floorDiv(n, 1_000_000_000L), Math.floorMod(n, 1_000_000_000L))
    }
}

/** A row of `GROUP BY category`. */
data class CategoryRow(val category: String, val count: Int)

/** A row a bulk delete matched. */
data class MatchRow(val id: Long, val category: String, val key: String)
