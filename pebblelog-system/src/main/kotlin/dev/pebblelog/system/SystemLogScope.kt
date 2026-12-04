package dev.pebblelog.system

import java.util.Collections
import java.util.Locale

enum class SystemLogBuffer(internal val argument: String) { MAIN("main"), SYSTEM("system") }

class SystemLogScope @JvmOverloads constructor(
    val packageName: String, val pid: Int, val buffer: SystemLogBuffer, val tag: String,
    codes: Set<String>, val durationMillis: Long = 30000, val maxEvents: Int = 64
) {
    val codes: Set<String> = Collections.unmodifiableSet(LinkedHashSet(codes))
    init {
        require(packageName.length <= 255 && packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")))
        require(pid > 0 && tag.matches(Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,22}")))
        require(this.codes.size in 1..32 && this.codes.all { it.matches(Regex("[A-Z][A-Z0-9_]{0,31}")) })
        require(durationMillis in 2000L..60000L && maxEvents in 1..256)
    }

    internal fun command(uid: Int, startMillis: Long): List<String> {
        require(uid >= 0 && startMillis > 0)
        val start = String.format(Locale.US, "%d.%03d", startMillis / 1000, startMillis % 1000)
        return listOf("/system/bin/logcat", "--pid=" + pid, "--uid=" + uid, "-b", buffer.argument,
            "-v", "threadtime", "-v", "epoch", "-v", "usec", "-T", start, tag + ":I", "*:S")
    }
}
