package io.github.chinmay28.homeapi.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Timestamps written the way the server writes them, so an export made on
 * the phone reads exactly like one made by `homeapi`.
 */
object GoTime {
    private val seconds = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss").withZone(ZoneOffset.UTC)

    /**
     * Go's `time.RFC3339Nano` of a UTC time, as encoding/json writes a
     * `time.Time`: the fraction has its trailing zeros dropped, and is left
     * out when it is zero ("2026-11-16T22:24:58Z").
     */
    fun rfc3339Nano(t: Instant): String {
        val base = seconds.format(t)
        val nanos = t.nano
        if (nanos == 0) return base + "Z"
        val frac = "%09d".format(nanos).trimEnd('0')
        return "$base.${frac}Z"
    }

    /** Go's `time.RFC3339` of a UTC time: whole seconds, as the export's `exported_at`. */
    fun rfc3339(t: Instant): String = seconds.format(t) + "Z"

    /**
     * A time as encoding/json reads it (RFC 3339, any fraction, any offset),
     * or null when it is not one.
     */
    fun parseRfc3339(text: String): Instant? = try {
        OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant()
    } catch (_: DateTimeParseException) {
        null
    }

    /**
     * A `created_at`/`updated_at` cell from a database the server wrote — the
     * old phone's full-stack mode kept its data in exactly that file. Two
     * shapes occur (internal/db/testdata/mattn-go-sqlite3.json has both):
     * the driver's "2006-01-02 15:04:05.999999999-07:00", and SQLite's
     * CURRENT_TIMESTAMP "2006-01-02 15:04:05", which is UTC. A "T" in place
     * of the space is accepted too.
     */
    fun parseSqlite(text: String): Instant? {
        val t = text.trim().replace('T', ' ')
        val m = Regex("""^(\d{4}-\d{2}-\d{2}) (\d{2}:\d{2}:\d{2})(\.\d{1,9})?(Z|[+-]\d{2}:\d{2})?$""").matchEntire(t)
            ?: return null
        val (date, time, frac, zone) = m.destructured
        return try {
            val local = LocalDateTime.parse("${date}T$time${frac}")
            val offset = if (zone.isEmpty() || zone == "Z") ZoneOffset.UTC else ZoneOffset.of(zone)
            local.toInstant(offset)
        } catch (_: Exception) {
            null
        }
    }
}
