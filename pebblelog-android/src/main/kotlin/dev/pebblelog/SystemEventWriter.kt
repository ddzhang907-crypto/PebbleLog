package dev.pebblelog

import dev.pebblelog.internal.NativeBridge

/** Storage ingress for normalized, authorized collector events. The collector owns platform authorization. */
object SystemEventWriter {
    private val tagPattern = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,22}")
    private val codePattern = Regex("[A-Z][A-Z0-9_]{0,31}")

    @JvmStatic fun write(priority: Int, tag: String, code: String, uid: Int, pid: Int, tid: Int,
                         sourceMillis: Long, buffer: String): Int {
        if (priority !in Log.INFO..Log.ASSERT || !tag.matches(tagPattern) || !code.matches(codePattern) ||
            uid < 0 || pid <= 0 || tid <= 0 || sourceMillis <= 0 || (buffer != "main" && buffer != "system"))
            return LogResult.INVALID_ARGUMENT
        if (PebbleLog.getInitializationResult() != PebbleLog.InitResult.READY) return LogResult.NOT_READY
        val value = "uid=$uid pid=$pid tid=$tid at=$sourceMillis buffer=$buffer event=$code"
        return try { NativeBridge.nativeWrite(priority, tag, value, 6) }
        catch (_: LinkageError) { LogResult.UNAVAILABLE }
    }
}
