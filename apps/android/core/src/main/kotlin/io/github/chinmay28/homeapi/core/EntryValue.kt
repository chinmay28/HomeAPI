package io.github.chinmay28.homeapi.core

/**
 * HomeAPI's value rules, ported so the phone treats a value exactly as the
 * server and its web GUI do.
 *
 * A value is stored as text, byte for byte as written (the server's
 * `value_text`). Whether that text *is JSON* — an object or an array that
 * parses — is decided by one rule, the server's `valueToRaw`: such text is
 * embedded in the API's `value` as-is, anything else is wrapped as
 * `{"data": "…"}`. Everything else here is the web GUI's reading of that
 * (frontend/src/api.js): show hand-formatted JSON as written, pretty-print
 * one-line JSON, preview on one line.
 */
object EntryValue {
    /**
     * internal/api's `valueToRaw`: the API's `value` for stored [text], as
     * compact JSON text. Objects and arrays are embedded; everything else is
     * `{"data": text}`.
     */
    fun toApiValue(text: String): String {
        val parsed = structured(text)
        return parsed?.compact() ?: Json.Obj(listOf("data" to Json.Str(text))).compact()
    }

    /**
     * internal/api's `rawToStoredValue`: what is stored for a request's JSON
     * `value`. A JSON string is unwrapped; anything else (object, array,
     * number…) is kept as the JSON text it was sent as; absent is "".
     */
    fun fromApiValue(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val v = Json.parseOrNull(raw)
        return if (v is Json.Str) v.value else raw
    }

    /** True when [text] is a JSON object or array: frontend `isJSONText`, server `valueToRaw`. */
    fun isJson(text: String): Boolean = structured(text) != null

    /** Two-space pretty-printed JSON, or null when [text] isn't an object or array. */
    fun formatJson(text: String): String? = structured(text)?.pretty()

    /**
     * The value as read on screen (frontend `readableValue`): hand-formatted
     * text is shown as written; JSON that arrived on one line is
     * pretty-printed.
     */
    fun readable(text: String): String =
        if (!text.contains('\n')) formatJson(text) ?: text else text

    /** One line for a list row (frontend `previewValue`): runs of whitespace become a space. */
    fun preview(text: String): String = text.replace(Regex("\\s+"), " ").trim()

    private fun structured(text: String): Json? {
        // Go's strings.TrimSpace and JS's trim() both strip Unicode
        // whitespace; Kotlin's trim() is the same set for what matters here.
        val t = text.trim()
        if (t.isEmpty() || (t[0] != '{' && t[0] != '[')) return null
        return Json.parseOrNull(t)
    }
}
