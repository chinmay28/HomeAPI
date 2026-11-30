package io.github.chinmay28.homeapi.core

/**
 * The dashboard's featured stats: frontend/src/prefs.js and Dashboard.js's
 * buildStat(), for the phone. The choice is a per-device view setting, kept
 * beside the app's other preferences and never in the entries, for the
 * reason prefs.js gives: entries are the person's data and show up in every
 * export.
 *
 * Ids are the web GUI's: `total`, `categories`, `server`, `largest`,
 * `category:<name>` and `entry:<key>`. Ids that no longer resolve are kept
 * and skipped, not pruned — a category or key comes back when it is written
 * again.
 */
object FeaturedStats {
    data class Option(val id: String, val label: String)

    val CORE = listOf(
        Option("total", "Total entries"),
        Option("categories", "Categories"),
        Option("server", "Server status"),
        Option("largest", "Largest category"),
    )

    val DEFAULT = listOf("total", "categories", "server")

    /** How much of a pinned value a card shows before it is cut off. */
    const val VALUE_MAX = 140

    /** Beyond this many characters a value is prose, set as running text. */
    const val VALUE_HEADLINE_MAX = 16

    enum class Tone { OK, BAD }

    data class Card(
        val id: String,
        val label: String,
        val value: String,
        val sub: String? = null,
        val tone: Tone? = null,
        val long: Boolean = false,
        /** The entry the card opens, for a pinned entry. */
        val entryId: Long? = null,
    )

    fun categoryId(name: String) = "category:$name"
    fun entryId(key: String) = "entry:$key"
    fun category(id: String): String? = if (id.startsWith("category:")) id.removePrefix("category:") else null
    fun entryKey(id: String): String? = if (id.startsWith("entry:")) id.removePrefix("entry:") else null

    /** A saved list, or the defaults when there is none or it is unreadable. */
    fun read(saved: String?): List<String> {
        if (saved == null) return DEFAULT
        val v = Json.parseOrNull(saved) as? Json.Arr ?: return DEFAULT
        return v.items.filterIsInstance<Json.Str>().map { it.value }
    }

    fun write(ids: List<String>): String = Json.Arr(ids.map { Json.Str(it) }).compact()

    /** Ticking appends, so the row stays in the order it was built; unticking removes. */
    fun toggle(ids: List<String>, id: String): List<String> = if (id in ids) ids - id else ids + id

    /**
     * The cards for [ids], in order. The phone has no server, so `server`
     * reads "On this phone" — the honest answer to "is it up".
     */
    fun cards(
        ids: List<String>,
        categories: List<CategoryInfo>,
        pinned: Map<String, Entry?>,
        version: String,
    ): List<Card> = ids.mapNotNull { id -> card(id, categories, pinned, version) }

    private fun card(id: String, categories: List<CategoryInfo>, pinned: Map<String, Entry?>, version: String): Card? {
        entryKey(id)?.let { key ->
            if (!pinned.containsKey(key)) return Card(id, key, "…")
            val e = pinned[key] ?: return null
            val preview = EntryValue.preview(e.value)
            val shown = if (preview.length > VALUE_MAX) preview.take(VALUE_MAX) + "…" else preview
            return Card(id, e.key, shown.ifEmpty { "—" }, sub = e.category, long = preview.length > VALUE_HEADLINE_MAX, entryId = e.id)
        }
        category(id)?.let { name ->
            val c = categories.firstOrNull { it.name == name } ?: return null
            return Card(id, c.name, c.count.toString(), sub = "entries")
        }
        return when (id) {
            "total" -> Card(id, "Total entries", categories.sumOf { it.count }.toString())
            "categories" -> Card(id, "Categories", categories.size.toString())
            "server" -> Card(id, "Server", "On this phone", sub = version, tone = Tone.OK)
            "largest" -> categories.reduceOrNull { a, b -> if (b.count > a.count) b else a }
                ?.let { Card(id, "Largest category", it.name, sub = "${it.count} entries") }
            else -> null
        }
    }
}
