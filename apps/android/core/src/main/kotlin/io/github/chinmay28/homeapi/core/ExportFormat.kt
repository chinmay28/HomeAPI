package io.github.chinmay28.homeapi.core

/**
 * HomeAPI's export file (`GET /api/export`, format version "1"), which is
 * also what moves data between the phone and a server: export on one, import
 * on the other.
 *
 * Written the way the web GUI's Settings → Export saves it —
 * `JSON.stringify(data, null, 2)` of the server's answer — so a phone export
 * and a browser export are the same file:
 *
 *     {
 *       "version": "1",
 *       "exported_at": "2026-11-30T12:00:00Z",
 *       "entries": [
 *         { "id": 1, "category": "…", "key": "…", "value": "<stored text>",
 *           "created_at": "<RFC 3339>", "updated_at": "<RFC 3339>" }
 *       ]
 *     }
 *
 * `value` is always the stored text as a JSON string — never the API's
 * `{"data": …}` envelope — which is what keeps old backups importable.
 */
data class ExportData(val version: String, val exportedAt: String, val entries: List<Entry>) {
    fun toJson(): Json = Json.Obj(
        listOf(
            "version" to Json.Str(version),
            "exported_at" to Json.Str(exportedAt),
            "entries" to Json.Arr(entries.map(::entryJson)),
        ),
    )

    /** The file's text. */
    fun write(): String = toJson().pretty()

    /** `homeapi-export-2026-11-30.json`, the web GUI's name for it. */
    fun fileName(): String = "homeapi-export-${exportedAt.take(10)}.json"

    companion object {
        const val VERSION = "1"

        private fun entryJson(e: Entry) = Json.Obj(
            listOf(
                "id" to Json.Num(e.id.toString()),
                "category" to Json.Str(e.category),
                "key" to Json.Str(e.key),
                "value" to Json.Str(e.value),
                "created_at" to Json.Str(GoTime.rfc3339Nano(e.createdAt)),
                "updated_at" to Json.Str(GoTime.rfc3339Nano(e.updatedAt)),
            ),
        )
    }
}

/** An entry read from an import file: only these three fields are kept. */
data class ImportEntry(val category: String, val key: String, val value: String)

/**
 * Reading a file to import, as the web GUI and the server do between them:
 * the GUI takes the file's `entries` (or the file itself, when it is a bare
 * array) and the server decodes them into `models.Entry` — so a field of the
 * wrong type rejects the whole file, as Go's decoder does, while missing
 * fields and nulls are simply empty. Field names match as Go matches them:
 * exactly, else ignoring case. Unknown fields are ignored.
 */
object ImportFile {
    fun parse(text: String): List<ImportEntry> {
        val root = try {
            Json.parse(text)
        } catch (e: Json.ParseException) {
            throw ValidationException("That file is not JSON: ${e.message}")
        }
        // parsed.entries || parsed
        val list = (root as? Json.Obj)?.get("entries")?.takeUnless { it is Json.Null } ?: root
        val items = when (list) {
            is Json.Arr -> list.items
            is Json.Null -> emptyList()
            else -> throw ValidationException(INVALID)
        }
        return items.map(::entry)
    }

    private fun entry(v: Json): ImportEntry {
        if (v is Json.Null) return ImportEntry("", "", "")
        if (v !is Json.Obj) throw ValidationException(INVALID)
        id(v["id"])
        time(v["created_at"])
        time(v["updated_at"])
        return ImportEntry(string(v["category"]), string(v["key"]), string(v["value"]))
    }

    private fun string(v: Json?): String = when (v) {
        null, Json.Null -> ""
        is Json.Str -> v.value
        else -> throw ValidationException(INVALID)
    }

    /** An int64, or the file is rejected (Go: cannot unmarshal into int64). */
    private fun id(v: Json?) {
        when (v) {
            null, Json.Null -> Unit
            is Json.Num -> if (v.text.toLongOrNull() == null) throw ValidationException(INVALID)
            else -> throw ValidationException(INVALID)
        }
    }

    /** A time.Time: RFC 3339 text, or the file is rejected. */
    private fun time(v: Json?) {
        when (v) {
            null, Json.Null -> Unit
            is Json.Str -> if (GoTime.parseRfc3339(v.value) == null) throw ValidationException(INVALID)
            else -> throw ValidationException(INVALID)
        }
    }

    /** The server's answer to a body it cannot decode. */
    const val INVALID = "Invalid JSON body"
}
