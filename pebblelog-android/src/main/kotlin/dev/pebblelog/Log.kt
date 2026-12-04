package dev.pebblelog

/** Per-call admission results shared by JVM and Native callers. */
object LogResult {
    const val ACCEPTED = 0
    const val FILTERED = 1
    const val LOGCAT_ONLY = 2
    const val NOT_READY = -1
    const val QUEUE_FULL = -2
    const val INVALID_ARGUMENT = -3
    const val CLOSED = -4
    const val UNAVAILABLE = -5
}

object Log {
    const val DEBUG = 3

    /** ACCEPTED means enqueued. Durability is a separate operation. */
    @JvmStatic
    fun d(tag: String?, message: String?): Int {
        if (tag.isNullOrEmpty() || message == null) return LogResult.INVALID_ARGUMENT
        return PebbleLog.writeDebug(tag, message)
    }
}
