package dev.pebblelog.system

import java.io.Reader

internal class SystemLogInput(reader: Reader) {
    private val input = reader.buffered()

    /** Discard the whole line on overflow. Never return a valid-looking suffix of a rejected line. */
    fun next(): String? {
        val text = StringBuilder()
        var overflow = false
        while (true) {
            val c = input.read()
            if (c == -1 || c == 10) {
                if (!overflow && text.isNotEmpty()) return text.toString()
                if (c == -1) return null
                text.setLength(0)
                overflow = false
            } else if (!overflow) {
                if (text.length == 320) overflow = true else text.append(c.toChar())
            }
        }
    }
}

internal data class ScopedEntry(val millis: Long, val tid: Int, val level: Char, val code: String?) {
    val isChallenge get() = code == null
}

private val header = Regex("""\s*(\d{1,12})\.(\d{3,6})\s+(\d{1,10})\s+(\d{1,10})\s+([IWEFA])\s+([A-Za-z0-9_.-]{1,23})\s*: (.{1,96})""")

internal fun SystemLogScope.parse(line: String, from: Long, until: Long, challenge: String): ScopedEntry? {
    if (line.length > 320) return null
    val fields = header.matchEntire(line)?.groupValues ?: return null
    val millis = fields[1].toLong() * 1000 + fields[2].take(3).toInt()
    val tid = fields[4].toIntOrNull() ?: return null
    if (millis !in from..until || fields[3].toIntOrNull() != pid || tid <= 0 || fields[6] != tag) return null
    val body = fields[7]
    val code = when {
        body == "PB_CHALLENGE " + challenge -> null
        body.startsWith("PB_EVENT ") -> body.substring(9).takeIf { it in codes } ?: return null
        else -> return null
    }
    return ScopedEntry(millis, tid, fields[5][0], code)
}
