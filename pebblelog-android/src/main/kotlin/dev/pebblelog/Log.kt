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

fun interface LogMessageSupplier { fun get(): String? }

object Log {
    const val VERBOSE = 2
    const val DEBUG = 3
    const val INFO = 4
    const val WARN = 5
    const val ERROR = 6
    const val ASSERT = 7

    @JvmStatic fun v(tag: String?, message: String?) = println(VERBOSE, tag, message)
    @JvmStatic fun v(tag: String?, message: String?, tr: Throwable?) = withTrace(VERBOSE, tag, message, tr)
    @JvmStatic fun d(tag: String?, message: String?) = println(DEBUG, tag, message)
    @JvmStatic fun d(tag: String?, message: String?, tr: Throwable?) = withTrace(DEBUG, tag, message, tr)
    @JvmStatic fun i(tag: String?, message: String?) = println(INFO, tag, message)
    @JvmStatic fun i(tag: String?, message: String?, tr: Throwable?) = withTrace(INFO, tag, message, tr)
    @JvmStatic fun w(tag: String?, message: String?) = println(WARN, tag, message)
    @JvmStatic fun w(tag: String?, tr: Throwable?) = withTrace(WARN, tag, if (tr == null) null else "", tr)
    @JvmStatic fun w(tag: String?, message: String?, tr: Throwable?) = withTrace(WARN, tag, message, tr)
    @JvmStatic fun e(tag: String?, message: String?) = println(ERROR, tag, message)
    @JvmStatic fun e(tag: String?, message: String?, tr: Throwable?) = withTrace(ERROR, tag, message, tr)
    @JvmStatic fun wtf(tag: String?, message: String?) = println(ASSERT, tag, message)
    @JvmStatic fun wtf(tag: String?, tr: Throwable?) = withTrace(ASSERT, tag, if (tr == null) null else "", tr)
    @JvmStatic fun wtf(tag: String?, message: String?, tr: Throwable?) = withTrace(ASSERT, tag, message, tr)

    /** ACCEPTED means enqueued. Durability is a separate operation. */
    @JvmStatic fun println(priority: Int, tag: String?, message: String?) = PebbleLog.write(priority, tag, message)
    @JvmStatic fun isLoggable(tag: String?, priority: Int) = PebbleLog.admission(priority, tag) == LogResult.ACCEPTED

    @JvmStatic fun getStackTraceString(tr: Throwable?): String {
        if (tr == null) return ""
        val buffer = java.io.StringWriter()
        java.io.PrintWriter(buffer).use { tr.printStackTrace(it) }
        return buffer.toString()
    }

    @JvmStatic fun d(tag: String?, supplier: LogMessageSupplier?): Int {
        if (supplier == null) return LogResult.INVALID_ARGUMENT
        val gate = PebbleLog.admission(DEBUG, tag)
        if (gate != LogResult.ACCEPTED) return gate
        val message = try { supplier.get() } catch (_: RuntimeException) { return LogResult.UNAVAILABLE }
        return println(DEBUG, tag, message)
    }

    private fun withTrace(priority: Int, tag: String?, message: String?, tr: Throwable?): Int {
        if (message == null) return LogResult.INVALID_ARGUMENT
        val gate = PebbleLog.admission(priority, tag)
        if (gate != LogResult.ACCEPTED) return gate
        if (tr == null) return println(priority, tag, message)
        val trace = getStackTraceString(tr)
        return println(priority, tag, if (message.isEmpty()) trace else "$message\n$trace")
    }
}
