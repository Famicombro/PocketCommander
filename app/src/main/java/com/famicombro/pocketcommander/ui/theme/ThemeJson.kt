package com.famicombro.pocketcommander.ui.theme

// Strict JSON for untrusted theme files. Size is bounded by ThemeFile, nesting by value().
internal class ThemeJson(private val text: String, private val settings: Boolean = false,
                         private val retainArrays: Boolean = settings) {
    private var pos = 0
    private var remaining = 100_000
    private val unicode = Charsets.UTF_8.newEncoder()

    fun read(): Map<String, Any?> {
        val root = obj(0)
        spaces()
        require(pos == text.length)
        return root
    }

    private fun spaces() {
        while (pos < text.length && text[pos] in " \t\r\n") pos++
    }

    private fun take(c: Char): Boolean {
        spaces()
        if (text.getOrNull(pos) != c) return false
        pos++
        return true
    }

    private fun obj(depth: Int): Map<String, Any?> {
        require(take('{'))
        val fields = mutableMapOf<String, Any?>()
        if (!take('}')) {
            do {
                val key = string()
                require(key !in fields && take(':'))
                fields[key] = value(depth + 1)
            } while (take(','))
            require(take('}'))
        }
        return fields
    }

    private fun value(depth: Int): Any? {
        require(depth <= 16 && (!retainArrays || --remaining >= 0))
        spaces()
        return when (text.getOrNull(pos)) {
            '{' -> obj(depth)
            '"' -> string()
            '[' -> {
                pos++
                val array = if (retainArrays) mutableListOf<Any?>() else null
                if (!take(']')) {
                    do {
                        val item = value(depth + 1)
                        array?.add(item)
                    } while (take(','))
                    require(take(']'))
                }
                array ?: Unit
            }
            else -> {
                val start = pos
                while (pos < text.length && text[pos] !in " \t\r\n,]}") pos++
                when (val token = text.substring(start, pos)) {
                    "true" -> true
                    "false" -> false
                    "null" -> null
                    else -> {
                        require(number.matches(token))
                        if (settings) token.toLong() else token.toLongOrNull()
                    }
                }
            }
        }
    }

    private fun string(): String {
        require(take('"'))
        val result = StringBuilder()
        while (pos < text.length) {
            val c = text[pos++]
            require(c >= ' ')
            when (c) {
                '"' -> return result.toString().also { require(unicode.canEncode(it)) }
                '\\' -> {
                    require(pos < text.length)
                    when (val escape = text[pos++]) {
                        '"', '\\', '/' -> result.append(escape)
                        'b' -> result.append('\b')
                        'f' -> result.append('\u000c')
                        'n' -> result.append('\n')
                        'r' -> result.append('\r')
                        't' -> result.append('\t')
                        'u' -> {
                            require(pos + 4 <= text.length)
                            val digits = text.substring(pos, pos + 4)
                            require(digits.all { it in "0123456789abcdefABCDEF" })
                            result.append(digits.toInt(16).toChar())
                            pos += 4
                        }
                        else -> throw IllegalArgumentException()
                    }
                }
                else -> result.append(c)
            }
        }
        throw IllegalArgumentException()
    }

    private companion object {
        val number = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
    }
}
