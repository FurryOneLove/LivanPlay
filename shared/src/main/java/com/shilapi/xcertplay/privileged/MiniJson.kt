package com.shilapi.xcertplay.privileged

/**
 * Flat JSON objects (string, number, boolean, null values) for the helper protocol. It does not use
 * `org.json`, so the same code runs under `app_process`, in the app and in plain JVM unit tests.
 */
internal object MiniJson {
    fun write(values: Map<String, Any?>): String = buildString {
        append('{')
        var first = true
        for ((key, value) in values) {
            if (!first) append(',')
            first = false
            string(key); append(':')
            when (value) {
                null -> append("null")
                is Boolean, is Int, is Long -> append(value.toString())
                else -> string(value.toString())
            }
        }
        append('}')
    }

    /** Null when [text] is not one flat object. Numbers come back as Long, the rest as written. */
    fun parse(text: String): Map<String, Any?>? = try {
        Reader(text.trim()).obj()
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun StringBuilder.string(value: String) {
        append('"')
        for (c in value) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }

    private class Reader(private val s: String) {
        private var i = 0

        fun obj(): Map<String, Any?> {
            expect('{')
            val out = linkedMapOf<String, Any?>()
            skip()
            if (peek() == '}') { i++; end(); return out }
            while (true) {
                skip()
                val key = string()
                skip(); expect(':'); skip()
                out[key] = value()
                skip()
                when (next()) {
                    ',' -> continue
                    '}' -> break
                    else -> fail()
                }
            }
            end()
            return out
        }

        private fun value(): Any? = when (val c = peek()) {
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> if (c == '-' || c.isDigit()) number() else fail()
        }

        private fun literal(word: String, result: Any?): Any? {
            if (!s.startsWith(word, i)) fail()
            i += word.length
            return result
        }

        private fun number(): Long {
            val start = i
            if (peek() == '-') i++
            while (i < s.length && s[i].isDigit()) i++
            return s.substring(start, i).toLongOrNull() ?: fail()
        }

        private fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                if (i >= s.length) fail()
                when (val c = s[i++]) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (i >= s.length) fail()
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> out.append(e)
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000c')
                            'u' -> {
                                if (i + 4 > s.length) fail()
                                out.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: fail())
                                i += 4
                            }
                            else -> fail()
                        }
                    }
                    else -> out.append(c)
                }
            }
        }

        private fun skip() { while (i < s.length && s[i].isWhitespace()) i++ }
        private fun peek(): Char = if (i < s.length) s[i] else fail()
        private fun next(): Char = if (i < s.length) s[i++] else fail()
        private fun expect(c: Char) { if (next() != c) fail() }
        private fun end() { skip(); if (i != s.length) fail() }
        private fun fail(): Nothing = throw IllegalArgumentException("bad json at $i")
    }
}
