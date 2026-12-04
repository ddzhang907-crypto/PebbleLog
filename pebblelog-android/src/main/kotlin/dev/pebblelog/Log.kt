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

    /** Positive for actual acceptance or Logcat output, zero for filtering, negative on failure. */
    private fun result(status: Int): Int = when (status) {
        LogResult.ACCEPTED, LogResult.LOGCAT_ONLY -> 1
        LogResult.FILTERED -> 0
        else -> status
    }

    @JvmStatic fun v(tag: String?, message: String?) = result(LogAdmission.v(tag, message))
    @JvmStatic fun v(tag: String?, message: String?, tr: Throwable?) = result(LogAdmission.v(tag, message, tr))
    @JvmStatic fun d(tag: String?, message: String?) = result(LogAdmission.d(tag, message))
    @JvmStatic fun d(tag: String?, message: String?, tr: Throwable?) = result(LogAdmission.d(tag, message, tr))
    @JvmStatic fun dLazy(tag: String?, supplier: LogMessageSupplier?) = result(LogAdmission.dLazy(tag, supplier))
    @JvmStatic fun i(tag: String?, message: String?) = result(LogAdmission.i(tag, message))
    @JvmStatic fun i(tag: String?, message: String?, tr: Throwable?) = result(LogAdmission.i(tag, message, tr))
    @JvmStatic fun w(tag: String?, message: String?) = result(LogAdmission.w(tag, message))
    @JvmStatic fun w(tag: String?, tr: Throwable?) = result(LogAdmission.w(tag, tr))
    @JvmStatic fun w(tag: String?, message: String?, tr: Throwable?) = result(LogAdmission.w(tag, message, tr))
    @JvmStatic fun e(tag: String?, message: String?) = result(LogAdmission.e(tag, message))
    @JvmStatic fun e(tag: String?, message: String?, tr: Throwable?) = result(LogAdmission.e(tag, message, tr))
    @JvmStatic fun wtf(tag: String?, message: String?) = result(LogAdmission.wtf(tag, message))
    @JvmStatic fun wtf(tag: String?, tr: Throwable?) = result(LogAdmission.wtf(tag, tr))
    @JvmStatic fun wtf(tag: String?, message: String?, tr: Throwable?) = result(LogAdmission.wtf(tag, message, tr))
    @JvmStatic fun println(priority: Int, tag: String?, message: String?) = result(LogAdmission.println(priority, tag, message))
    @JvmStatic fun isLoggable(tag: String?, priority: Int) = PebbleLog.admission(priority, tag) == LogResult.ACCEPTED
    @JvmStatic fun getStackTraceString(tr: Throwable?): String = if (tr == null) "" else android.util.Log.getStackTraceString(tr)
}

/** Exact per-call admission. Use LogResult when inspecting storage or fallback status. */
object LogAdmission {
    @JvmStatic fun v(tag: String?, message: String?) = println(Log.VERBOSE, tag, message)
    @JvmStatic fun v(tag: String?, message: String?, tr: Throwable?) = withTrace(Log.VERBOSE, tag, message, tr)
    @JvmStatic fun d(tag: String?, message: String?) = println(Log.DEBUG, tag, message)
    @JvmStatic fun d(tag: String?, message: String?, tr: Throwable?) = withTrace(Log.DEBUG, tag, message, tr)
    @JvmStatic fun i(tag: String?, message: String?) = println(Log.INFO, tag, message)
    @JvmStatic fun i(tag: String?, message: String?, tr: Throwable?) = withTrace(Log.INFO, tag, message, tr)
    @JvmStatic fun w(tag: String?, message: String?) = println(Log.WARN, tag, message)
    @JvmStatic fun w(tag: String?, tr: Throwable?) = withTrace(Log.WARN, tag, if (tr == null) null else "", tr)
    @JvmStatic fun w(tag: String?, message: String?, tr: Throwable?) = withTrace(Log.WARN, tag, message, tr)
    @JvmStatic fun e(tag: String?, message: String?) = println(Log.ERROR, tag, message)
    @JvmStatic fun e(tag: String?, message: String?, tr: Throwable?) = withTrace(Log.ERROR, tag, message, tr)
    @JvmStatic fun wtf(tag: String?, message: String?) = println(Log.ASSERT, tag, message)
    @JvmStatic fun wtf(tag: String?, tr: Throwable?) = withTrace(Log.ASSERT, tag, if (tr == null) null else "", tr)
    @JvmStatic fun wtf(tag: String?, message: String?, tr: Throwable?) = withTrace(Log.ASSERT, tag, message, tr)

    /** ACCEPTED means enqueued. Durability is a separate operation. */
    @JvmStatic fun println(priority: Int, tag: String?, message: String?) = PebbleLog.write(priority, tag, message)

    @JvmStatic fun dLazy(tag: String?, supplier: LogMessageSupplier?): Int {
        if (supplier == null) return LogResult.INVALID_ARGUMENT
        val gate = PebbleLog.admission(Log.DEBUG, tag)
        if (gate != LogResult.ACCEPTED) return gate
        val message = try { supplier.get() } catch (_: RuntimeException) { return LogResult.UNAVAILABLE }
        return println(Log.DEBUG, tag, message)
    }

    private fun withTrace(priority: Int, tag: String?, message: String?, tr: Throwable?): Int {
        if (message == null) return LogResult.INVALID_ARGUMENT
        val gate = PebbleLog.admission(priority, tag)
        if (gate != LogResult.ACCEPTED) return gate
        if (tr == null) return println(priority, tag, message)
        val trace = Log.getStackTraceString(tr)
        return println(priority, tag, if (trace.isEmpty()) message else if (message.isEmpty()) trace else "$message\n$trace")
    }
}
