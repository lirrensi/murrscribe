package com.murrscribe.engine.remote

/**
 * Minimal JSON reader/writer for provider responses and request bodies.
 *
 * Providers nest the transcript differently (Deepgram channels/alternatives,
 * Google results/alternatives, Azure NBest, …), so the old single-field
 * string extractor is not enough on its own. This is a small recursive
 * descent parser returning Map<String, Any?> / List<Any?> / String /
 * Double / Boolean / null — just enough for those shapes, no new dependency
 * in the APK. Numbers come back as Double (word timings/durations are the
 * only numerics we consume).
 */
object MiniJson {

    fun parse(text: String): Any? = Parser(text).parseTop()

    /** JSON string literal for [value], quotes included. */
    fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2).append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c.code < 0x20) sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    private class Parser(private val text: String) {
        private var i = 0

        fun parseTop(): Any? {
            val v = value()
            ws()
            require(i == text.length) { "trailing characters at $i" }
            return v
        }

        private fun ws() {
            while (i < text.length && text[i].isWhitespace()) i++
        }

        private fun peek(): Char {
            ws()
            require(i < text.length) { "unexpected end of JSON" }
            return text[i]
        }

        private fun value(): Any? = when (peek()) {
            '{' -> obj()
            '[' -> arr()
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> number()
        }

        private fun literal(word: String, result: Any?): Any? {
            require(text.startsWith(word, i)) { "bad literal at $i" }
            i += word.length
            return result
        }

        private fun obj(): Map<String, Any?> {
            i++ // {
            val out = LinkedHashMap<String, Any?>()
            if (peek() == '}') {
                i++
                return out
            }
            while (true) {
                val key = string()
                require(peek() == ':') { "expected ':' at $i" }
                i++
                out[key] = value()
                when (peek()) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return out
                    }
                    else -> error("expected ',' or '}' at $i")
                }
            }
        }

        private fun arr(): List<Any?> {
            i++ // [
            val out = ArrayList<Any?>()
            if (peek() == ']') {
                i++
                return out
            }
            while (true) {
                out += value()
                when (peek()) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return out
                    }
                    else -> error("expected ',' or ']' at $i")
                }
            }
        }

        private fun string(): String {
            ws()
            require(i < text.length && text[i] == '"') { "expected string at $i" }
            i++
            val sb = StringBuilder()
            while (i < text.length) {
                val c = text[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        require(i < text.length) { "unterminated escape" }
                        when (val e = text[i++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                require(i + 4 <= text.length) { "bad \\u escape" }
                                val hex = text.substring(i, i + 4).toIntOrNull(16)
                                    ?: error("bad \\u escape at $i")
                                sb.append(hex.toChar())
                                i += 4
                            }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            error("unterminated string")
        }

        private fun number(): Double {
            val start = i
            if (i < text.length && text[i] == '-') i++
            while (i < text.length && (text[i].isDigit() || text[i] in ".eE+-")) i++
            require(i > start) { "bad number at $start" }
            return text.substring(start, i).toDouble()
        }
    }
}

/** Typed accessors over [MiniJson] values, so parsers read like the API docs. */
internal fun Any?.asObject(): Map<String, Any?>? {
    val map = this as? Map<*, *> ?: return null
    val out = LinkedHashMap<String, Any?>()
    for ((k, v) in map) out[k.toString()] = v
    return out
}

internal fun Any?.asList(): List<Any?>? = this as? List<*>

internal fun Map<String, Any?>.str(key: String): String? = this[key] as? String

internal fun Map<String, Any?>.obj(key: String): Map<String, Any?>? = this[key].asObject()

internal fun Map<String, Any?>.list(key: String): List<Any?>? = this[key].asList()

internal fun Map<String, Any?>.num(key: String): Double? = this[key] as? Double
