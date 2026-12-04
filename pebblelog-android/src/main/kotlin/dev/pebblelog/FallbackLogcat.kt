package dev.pebblelog

private fun render(text: String, limit: Int, chunkSize: Int, emit: (String) -> Boolean): Boolean {
    val chunk = StringBuilder()
    var consumed = 0
    var displayed = 0
    var i = 0
    while (i < text.length) {
        val scalar = text.codePointAt(i)
        val value = if (scalar in 0xd800..0xdfff) 0xfffd else scalar
        val bytes = when { value < 0x80 -> 1; value < 0x800 -> 2; value < 0x10000 -> 3; else -> 4 }
        if (bytes > limit - consumed) break
        val width = if (value == 0) 2 else bytes
        if (displayed + width > chunkSize) {
            if (!emit(chunk.toString())) return false
            chunk.setLength(0)
            displayed = 0
        }
        if (value == 0) chunk.append("\\0") else chunk.appendCodePoint(value)
        consumed += bytes
        displayed += width
        i += Character.charCount(scalar)
    }
    return emit(chunk.toString())
}

internal fun mirrorFallback(priority: Int, tag: String, message: String): Int {
    if (tag.length > 21845 && tag.toByteArray().size > 65535) return LogResult.INVALID_ARGUMENT
    var name = ""
    render(tag, 23, 23) { if (name.isEmpty()) name = it; false }
    return try {
        val sent = render(message, 256 * 1024, 3000) { android.util.Log.println(priority, name, it) > 0 }
        if (sent) LogResult.LOGCAT_ONLY else LogResult.UNAVAILABLE
    } catch (_: RuntimeException) { LogResult.UNAVAILABLE }
}
