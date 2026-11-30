package io.github.chinmay28.homeapi.core

/**
 * A small, strict JSON reader and writer.
 *
 * Strict on purpose: whether a value is "a JSON object or array" decides how
 * HomeAPI shows it (and how the server embeds it in `value`), and that rule is
 * Go's `json.Valid` — RFC 8259, nothing more. org.json, which Android ships,
 * accepts single quotes, bare words and trailing commas, so it would call text
 * JSON that the server calls plain text. Objects keep their key order and
 * numbers keep their spelling, so formatting text never reorders or rewrites
 * what the author typed beyond the whitespace.
 */
sealed class Json {
    data class Obj(val members: List<Pair<String, Json>>) : Json() {
        /** The first member named [name], as Go's decoder matches a field. */
        operator fun get(name: String): Json? =
            members.firstOrNull { it.first == name }?.second
                ?: members.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
    }

    data class Arr(val items: List<Json>) : Json()
    data class Str(val value: String) : Json()

    /** A number exactly as written. */
    data class Num(val text: String) : Json()
    data class Bool(val value: Boolean) : Json()
    data object Null : Json()

    /** Compact, as `JSON.stringify(v)` writes it. */
    fun compact(): String = StringBuilder().also { write(it, null, 0) }.toString()

    /** Two-space indented, as `JSON.stringify(v, null, 2)` writes it. */
    fun pretty(): String = StringBuilder().also { write(it, "  ", 0) }.toString()

    private fun write(out: StringBuilder, indent: String?, depth: Int) {
        fun newline(d: Int) {
            if (indent != null) {
                out.append('\n')
                repeat(d) { out.append(indent) }
            }
        }
        when (this) {
            is Obj -> {
                if (members.isEmpty()) { out.append("{}"); return }
                out.append('{')
                members.forEachIndexed { i, (k, v) ->
                    if (i > 0) out.append(',')
                    newline(depth + 1)
                    quote(k, out)
                    out.append(if (indent != null) ": " else ":")
                    v.write(out, indent, depth + 1)
                }
                newline(depth)
                out.append('}')
            }
            is Arr -> {
                if (items.isEmpty()) { out.append("[]"); return }
                out.append('[')
                items.forEachIndexed { i, v ->
                    if (i > 0) out.append(',')
                    newline(depth + 1)
                    v.write(out, indent, depth + 1)
                }
                newline(depth)
                out.append(']')
            }
            is Str -> quote(value, out)
            is Num -> out.append(text)
            is Bool -> out.append(value)
            Null -> out.append("null")
        }
    }

    class ParseException(message: String) : Exception(message)

    companion object {
        /** Parses [text] as exactly one JSON value, surrounding whitespace allowed. */
        fun parse(text: String): Json = Parser(text).run {
            ws()
            val v = value(0)
            ws()
            if (pos != text.length) fail("unexpected text after the value")
            v
        }

        fun parseOrNull(text: String): Json? = try {
            parse(text)
        } catch (_: ParseException) {
            null
        }

        /** [s] as a JSON string literal, escaped as JSON.stringify escapes it. */
        fun quote(s: String): String = StringBuilder().also { quote(s, it) }.toString()

        private fun quote(s: String, out: StringBuilder) {
            out.append('"')
            for (c in s) {
                when (c) {
                    '"' -> out.append("\\\"")
                    '\\' -> out.append("\\\\")
                    '\n' -> out.append("\\n")
                    '\r' -> out.append("\\r")
                    '\t' -> out.append("\\t")
                    '\b' -> out.append("\\b")
                    '\u000c' -> out.append("\\f")
                    else -> if (c < ' ') out.append("\\u%04x".format(c.code)) else out.append(c)
                }
            }
            out.append('"')
        }

        private const val MAX_DEPTH = 10_000
    }

    private class Parser(val s: String) {
        var pos = 0

        fun fail(why: String): Nothing = throw ParseException("$why at offset $pos")

        fun ws() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\n' || s[pos] == '\r')) pos++
        }

        fun value(depth: Int): Json {
            if (depth > MAX_DEPTH) fail("nested too deeply")
            if (pos >= s.length) fail("unexpected end")
            return when (val c = s[pos]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> Str(string())
                't' -> literal("true", Bool(true))
                'f' -> literal("false", Bool(false))
                'n' -> literal("null", Null)
                else -> if (c == '-' || c in '0'..'9') number() else fail("unexpected '$c'")
            }
        }

        fun literal(word: String, v: Json): Json {
            if (!s.startsWith(word, pos)) fail("unexpected text")
            pos += word.length
            return v
        }

        fun obj(depth: Int): Json {
            pos++ // {
            val members = ArrayList<Pair<String, Json>>()
            ws()
            if (pos < s.length && s[pos] == '}') { pos++; return Obj(members) }
            while (true) {
                ws()
                if (pos >= s.length || s[pos] != '"') fail("expected a member name")
                val k = string()
                ws()
                if (pos >= s.length || s[pos] != ':') fail("expected ':'")
                pos++
                ws()
                members += k to value(depth + 1)
                ws()
                if (pos >= s.length) fail("unexpected end")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return Obj(members) }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        fun arr(depth: Int): Json {
            pos++ // [
            val items = ArrayList<Json>()
            ws()
            if (pos < s.length && s[pos] == ']') { pos++; return Arr(items) }
            while (true) {
                ws()
                items += value(depth + 1)
                ws()
                if (pos >= s.length) fail("unexpected end")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return Arr(items) }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        fun string(): String {
            pos++ // opening quote
            val out = StringBuilder()
            while (true) {
                if (pos >= s.length) fail("unterminated string")
                val c = s[pos++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        if (pos >= s.length) fail("unterminated escape")
                        when (val e = s[pos++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000c')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) fail("short \\u escape")
                                val hex = s.substring(pos, pos + 4)
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail("bad \\u escape")
                                out.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> fail("bad escape '\\$e'")
                        }
                    }
                    c < ' ' -> fail("control character in string")
                    else -> out.append(c)
                }
            }
        }

        fun number(): Json {
            val start = pos
            if (s[pos] == '-') pos++
            if (pos >= s.length) fail("bad number")
            if (s[pos] == '0') {
                pos++
            } else if (s[pos] in '1'..'9') {
                while (pos < s.length && s[pos] in '0'..'9') pos++
            } else {
                fail("bad number")
            }
            if (pos < s.length && s[pos] == '.') {
                pos++
                val d = pos
                while (pos < s.length && s[pos] in '0'..'9') pos++
                if (pos == d) fail("bad fraction")
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                val d = pos
                while (pos < s.length && s[pos] in '0'..'9') pos++
                if (pos == d) fail("bad exponent")
            }
            return Num(s.substring(start, pos))
        }
    }
}
