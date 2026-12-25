package com.example.neatly.sync

/**
 * JSON for sync files, as plain Kotlin values: null, Boolean, Long, String, List and Map (in order).
 * Unlike org.json it never turns one type into another or lets a name appear twice, so a damaged
 * file can't be read as something it isn't. Matches what the Windows app accepts.
 */
object Json {
    class Invalid(what: String) : Exception("Not valid JSON: $what")

    /** A number that isn't a whole one. Neatly doesn't use any, but must keep them as they are. */
    data class Number(val text: String)

    private const val MAX_DEPTH = 64
    private val number = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

    fun parse(text: String): Any? = Reader(text).run {
        value(0).also { space(); if (at != s.length) fail("something after the end") }
    }

    private class Reader(val s: String) {
        var at = 0
        fun fail(what: String): Nothing = throw Invalid("$what at $at")
        fun space() { while (at < s.length && s[at] in " \t\r\n") at++ }
        fun eat(c: Char) { if (at >= s.length || s[at] != c) fail("expected $c"); at++ }
        fun next(c: Char): Boolean { space(); return (at < s.length && s[at] == c).also { if (it) at++ } }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("too deep")
            space()
            if (at >= s.length) fail("too short")
            return when (s[at]) {
                '{' -> {
                    at++
                    val out = LinkedHashMap<String, Any?>()
                    if (next('}')) return out
                    do {
                        space()
                        val name = string()
                        space(); eat(':')
                        if (name in out) fail("a name twice")
                        out[name] = value(depth + 1)
                    } while (next(','))
                    space(); eat('}')
                    out
                }
                '[' -> {
                    at++
                    val out = ArrayList<Any?>()
                    if (next(']')) return out
                    do out += value(depth + 1) while (next(','))
                    space(); eat(']')
                    out
                }
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> {
                    // Cut the number out first: Android copies the whole text each time a pattern looks at it.
                    val from = at
                    while (at < s.length && (s[at] in '0'..'9' || s[at] in "+-.eE")) at++
                    val n = s.substring(from, at)
                    if (!number.matches(n)) { at = from; fail("unexpected character") }
                    n.toLongOrNull() ?: Number(n)
                }
            }
        }

        private fun word(w: String, v: Any?): Any? { if (!s.startsWith(w, at)) fail("unexpected word"); at += w.length; return v }

        private fun string(): String {
            eat('"')
            val out = StringBuilder()
            while (true) {
                if (at >= s.length) fail("unfinished text")
                val c = s[at++]
                when {
                    c == '"' -> return out.toString()
                    c < ' ' -> fail("control character")
                    c != '\\' -> out.append(c)
                    else -> {
                        if (at >= s.length) fail("unfinished text")
                        when (val e = s[at++]) {
                            '"', '\\', '/' -> out.append(e)
                            'b' -> out.append('\b'); 'f' -> out.append('\u000C'); 'n' -> out.append('\n'); 'r' -> out.append('\r'); 't' -> out.append('\t')
                            'u' -> {
                                val hex = s.substring(at, minOf(at + 4, s.length))
                                if (hex.length < 4 || hex.any { it !in "0123456789abcdefABCDEF" }) fail("bad escape")
                                out.append(hex.toInt(16).toChar()); at += 4
                            }
                            else -> fail("bad escape")
                        }
                    }
                }
            }
        }
    }

    fun write(value: Any?): String = StringBuilder().also { write(value, it) }.toString()

    private fun write(v: Any?, out: StringBuilder) {
        when (v) {
            null -> out.append("null")
            is Boolean, is Long, is Int -> out.append(v)
            is Number -> out.append(v.text)
            is String -> {
                out.append('"')
                for (c in v) when {
                    c == '"' || c == '\\' -> out.append('\\').append(c)
                    c == '\n' -> out.append("\\n")
                    c < ' ' || c.isSurrogate() -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    else -> out.append(c)
                }
                out.append('"')
            }
            is Map<*, *> -> {
                out.append('{')
                v.entries.forEachIndexed { i, (k, x) -> if (i > 0) out.append(','); write(k as String, out); out.append(':'); write(x, out) }
                out.append('}')
            }
            is List<*> -> {
                out.append('[')
                v.forEachIndexed { i, x -> if (i > 0) out.append(','); write(x, out) }
                out.append(']')
            }
            else -> error("Can't write ${v::class}")
        }
    }
}
