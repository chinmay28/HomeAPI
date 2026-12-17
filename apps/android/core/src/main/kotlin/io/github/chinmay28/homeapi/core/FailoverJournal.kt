package io.github.chinmay28.homeapi.core

import org.json.JSONArray
import org.json.JSONObject

/** One automatic switch, or the moment no server answered. */
data class FailoverEvent(
    /** Wall clock, milliseconds since the epoch; shown in the phone's locale and zone. */
    val atMs: Long,
    val kind: Kind,
    /** The server that stopped answering, as [ServerEntry.described]. */
    val from: String,
    /** Where the app went; null when nothing answered. */
    val to: String?,
    /** Why [from] was given up on, in plain words ([ProbeFailure.describe]). */
    val reason: String,
) {
    enum class Kind(val wire: String) {
        FAILOVER("failover"),
        NONE_REACHABLE("none-reachable"),
        ;

        companion object {
            fun of(wire: String): Kind? = entries.firstOrNull { it.wire == wire }
        }
    }
}

/**
 * The last [CAPACITY] failover events, newest first, kept across restarts as
 * JSON in the app's preferences. Manual switches are never recorded here.
 * Reading never throws: a corrupt journal is an empty one, and an event that
 * cannot be read is left out.
 */
data class FailoverJournal(val events: List<FailoverEvent> = emptyList()) {

    /** [e] on top; the oldest goes once there are more than [CAPACITY]. */
    fun add(e: FailoverEvent): FailoverJournal = FailoverJournal((listOf(e) + events).take(CAPACITY))

    fun toJson(): String = JSONArray().apply {
        for (e in events) {
            put(
                JSONObject()
                    .put("at", e.atMs)
                    .put("kind", e.kind.wire)
                    .put("from", e.from)
                    .put("to", e.to ?: JSONObject.NULL)
                    .put("reason", e.reason),
            )
        }
    }.toString()

    companion object {
        const val CAPACITY = 20

        fun parse(json: String?): FailoverJournal {
            if (json.isNullOrBlank()) return FailoverJournal()
            val arr = try {
                JSONArray(json)
            } catch (_: Exception) {
                return FailoverJournal()
            }
            val events = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val kind = FailoverEvent.Kind.of(o.optString("kind")) ?: return@mapNotNull null
                val at = o.optLong("at", -1)
                val from = o.optString("from")
                if (at < 0 || from.isEmpty()) return@mapNotNull null
                val to = if (o.isNull("to")) null else o.optString("to").ifEmpty { null }
                FailoverEvent(at, kind, from, to, o.optString("reason").ifEmpty { "unreachable" })
            }
            return FailoverJournal(events.sortedByDescending { it.atMs }.take(CAPACITY))
        }
    }
}
