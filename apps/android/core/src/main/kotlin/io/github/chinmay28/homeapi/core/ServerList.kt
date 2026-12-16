package io.github.chinmay28.homeapi.core

import org.json.JSONArray
import org.json.JSONObject

/** One server in "Connect to a server": where it is, and what the person calls it. */
data class ServerEntry(val origin: Origin, val name: String = "") {
    /** What the app calls it on the strip and in notices: the name, else the host. */
    val label: String get() = name.ifBlank { ModeSwitch.serverName(origin) }

    /** Name and address, for the journal and the list: "Pi (http://pi.local:9999)". */
    val described: String get() = if (name.isBlank()) origin.toString() else "$name ($origin)"
}

/**
 * The servers a thin client can open, in the order failover tries them, and
 * which one is in use ([activeIndex]).
 *
 * Every edit returns a new list (or the reason it was refused) and is checked
 * here: an address is read exactly as the single address always was
 * ([Origin.parse]), the same origin cannot be in the list twice, and the
 * active entry stays the same server through moves and removals. Order is
 * the person's preference and nothing reorders it on their behalf.
 */
data class ServerList(val entries: List<ServerEntry> = emptyList(), val activeIndex: Int = 0) {

    init {
        require(entries.isEmpty() || activeIndex in entries.indices) { "active index out of range" }
    }

    val size: Int get() = entries.size
    fun isEmpty(): Boolean = entries.isEmpty()

    /** The server in use, or null when there is none. */
    val active: ServerEntry? get() = entries.getOrNull(activeIndex)

    /** Every entry but the active one, in list order: where failover looks. */
    fun others(): List<Int> = entries.indices.filter { it != activeIndex }

    fun indexOf(origin: Origin): Int = entries.indexOfFirst { it.origin == origin }

    /** Adds a server at the end. The first one added is the one in use. */
    fun add(address: String, name: String = ""): Result<ServerList> = parse(address, except = -1).map { o ->
        ServerList(entries + ServerEntry(o, name.trim()), if (entries.isEmpty()) 0 else activeIndex)
    }

    /** Changes an entry's address or name, keeping its place in the list. */
    fun edit(index: Int, address: String, name: String = ""): Result<ServerList> {
        if (index !in entries.indices) return Result.failure(IllegalArgumentException("No such server."))
        return parse(address, except = index).map { o ->
            copy(entries = entries.toMutableList().also { it[index] = ServerEntry(o, name.trim()) })
        }
    }

    /**
     * Takes an entry out. The last one cannot go while the app is connecting
     * to a server ([inServerMode]): there would be nothing to open. Removing
     * the one in use moves to the entry that takes its place in the list.
     */
    fun remove(index: Int, inServerMode: Boolean): Result<ServerList> {
        if (index !in entries.indices) return Result.failure(IllegalArgumentException("No such server."))
        if (inServerMode && entries.size == 1) return Result.failure(LastServer())
        val rest = entries.filterIndexed { i, _ -> i != index }
        val active = when {
            rest.isEmpty() -> 0
            index < activeIndex -> activeIndex - 1
            index == activeIndex -> minOf(index, rest.size - 1)
            else -> activeIndex
        }
        return Result.success(ServerList(rest, active))
    }

    /** Moves an entry one place up (-1) or down (+1); the server in use stays in use. */
    fun move(index: Int, by: Int): ServerList {
        val to = index + by
        if (index !in entries.indices || to !in entries.indices || by == 0) return this
        val list = entries.toMutableList()
        val e = list.removeAt(index)
        list.add(to, e)
        val activeOrigin = entries[activeIndex].origin
        return ServerList(list, list.indexOfFirst { it.origin == activeOrigin })
    }

    /** Makes [index] the server in use. */
    fun use(index: Int): ServerList = if (index in entries.indices) copy(activeIndex = index) else this

    /**
     * Makes [address] the server in use: the entry that already has its
     * origin, else a new one at the end. What the first screen's Continue does.
     */
    fun useOrAdd(address: String): Result<ServerList> = Origin.parse(address).fold(
        onSuccess = { o ->
            val i = indexOf(o)
            if (i >= 0) Result.success(use(i)) else add(o.toString()).map { it.use(it.size - 1) }
        },
        onFailure = { Result.failure(it) },
    )

    /** `{"active":0,"servers":[{"address":"http://pi.local:9999","name":"Pi"}]}` */
    fun toJson(): String = JSONObject()
        .put("active", activeIndex)
        .put(
            "servers",
            JSONArray().apply {
                for (e in entries) put(JSONObject().put("address", e.origin.toString()).put("name", e.name))
            },
        )
        .toString()

    private fun parse(address: String, except: Int): Result<Origin> = Origin.parse(address).fold(
        onSuccess = { o ->
            val at = indexOf(o)
            if (at >= 0 && at != except) Result.failure(Duplicate(o)) else Result.success(o)
        },
        onFailure = { Result.failure(it) },
    )

    /** Refused: that origin is already an entry. */
    class Duplicate(val origin: Origin) : IllegalArgumentException("$origin is already in the list.")

    /** Refused: the last server cannot be removed while connecting to a server. */
    class LastServer : IllegalStateException("The app needs at least one server to connect to.")

    companion object {
        val EMPTY = ServerList()

        /**
         * The list as saved, or — before this version saved one — the single
         * address the app kept until now, as the first and only entry. A
         * saved list that cannot be read falls back the same way rather than
         * failing; entries whose address no longer reads are skipped.
         */
        fun restore(json: String?, legacyAddress: String?): ServerList =
            json?.let(::fromJson) ?: migrate(legacyAddress)

        /** The upgrade: the one remembered address becomes the whole list. */
        fun migrate(legacyAddress: String?): ServerList =
            legacyAddress?.let { EMPTY.add(it).getOrNull() } ?: EMPTY

        fun fromJson(json: String): ServerList? = try {
            val o = JSONObject(json)
            val arr = o.getJSONArray("servers")
            var list = EMPTY
            var active = 0
            val wanted = o.optInt("active", 0)
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                val next = list.add(e.optString("address"), e.optString("name")).getOrNull() ?: continue
                if (i == wanted) active = next.size - 1
                list = next
            }
            list.use(active)
        } catch (_: Exception) {
            null
        }
    }
}
