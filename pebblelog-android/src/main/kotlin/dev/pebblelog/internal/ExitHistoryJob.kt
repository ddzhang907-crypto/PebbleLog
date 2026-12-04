package dev.pebblelog.internal

import android.annotation.TargetApi
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import dev.pebblelog.Diagnostics
import dev.pebblelog.ExitHistoryStatus
import java.security.MessageDigest

internal object ExitHistoryJob {
    @Volatile var state = ExitHistoryStatus.DISABLED
        private set
    @Volatile private var worker: Thread? = null

    @Synchronized
    fun start(app: Context, encrypted: Boolean, captureTrace: Boolean) {
        if (Build.VERSION.SDK_INT < 30) { state = ExitHistoryStatus.UNSUPPORTED; return }
        try {
            if (DiagnosticJournal.processName(app) != app.applicationInfo.processName) {
                state = ExitHistoryStatus.SECONDARY_PROCESS
                return
            }
            val thread = Thread({
                val outcome = try {
                    DiagnosticJournal(app, encrypted).use { PlatformHistory.collect(app, it, captureTrace) }
                    ExitHistoryStatus.COMPLETE
                } catch (_: Exception) { ExitHistoryStatus.UNAVAILABLE }
                  catch (_: OutOfMemoryError) { ExitHistoryStatus.UNAVAILABLE }
                synchronized(this) {
                    if (worker === Thread.currentThread()) { state = outcome; worker = null }
                }
            }, "PebbleLog-exit-history")
            worker = thread
            state = ExitHistoryStatus.RUNNING
            thread.start()
        } catch (_: Exception) { worker = null; state = ExitHistoryStatus.UNAVAILABLE }
          catch (_: OutOfMemoryError) { worker = null; state = ExitHistoryStatus.UNAVAILABLE }
    }

    @Synchronized
    fun stop() {
        worker?.interrupt()
        worker = null
        state = ExitHistoryStatus.DISABLED
    }

    fun cancelled() = worker !== Thread.currentThread()
}

@TargetApi(30)
private object PlatformHistory {
    fun collect(app: Context, journal: DiagnosticJournal, captureTrace: Boolean) {
        val manager = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val limit = System.currentTimeMillis() - 7L * 86400000
        val history = manager.getHistoricalProcessExitReasons(app.packageName, 0, 16)
        for (exit in history) {
            if (ExitHistoryJob.cancelled()) return
            if (exit.packageUid != Process.myUid() || exit.timestamp < limit || exit.pid <= 0) continue
            val process = exit.processName ?: continue
            val signature = listOf(exit.packageUid, exit.pid, exit.timestamp, exit.reason, process).joinToString("/")
            val id = identity(signature)
            val record = journal.event("PROCESS_EXIT", exit.timestamp).apply { remove("sessionStart") }
                .put("eventId", id).put("process", process).put("pid", exit.pid).put("reason", exit.reason)
                .put("reasonName", reason(exit.reason)).put("status", exit.status).put("importance", exit.importance)
                .put("description", Diagnostics.clean(exit.description.orEmpty().take(512)))
            journal.record(record, id)
            if (captureTrace && !ExitHistoryJob.cancelled() && (exit.reason == ApplicationExitInfo.REASON_ANR ||
                    exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE)) trace(journal, exit, id)
        }
    }

    private fun identity(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun trace(journal: DiagnosticJournal, exit: ApplicationExitInfo, eventId: String) {
        val dataId = identity(eventId + "/trace/data")
        if (journal.contains(exit.timestamp, dataId)) return
        val native = exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
        val sample = if (native && Build.VERSION.SDK_INT < 31) TraceSample("unsupported_api")
            else ExitTrace.read { exit.traceInputStream }
        if (ExitHistoryJob.cancelled()) return
        val item = journal.event("EXIT_TRACE", exit.timestamp).apply { remove("sessionStart") }
            .put("eventId", eventId).put("process", exit.processName).put("pid", exit.pid)
            .put("format", if (native) "tombstone-protobuf" else "anr-trace")
            .put("traceStatus", sample.status).put("observedAt", System.currentTimeMillis())
            .put("bytes", sample.bytes?.size ?: 0)
        sample.bytes?.let { item.put("dataBase64", android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP)) }
        journal.record(item, if (sample.bytes != null) dataId else identity(eventId + "/trace/" + sample.status))
    }

    private fun reason(value: Int) = when (value) {
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_CRASH -> "JAVA_CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH"
        ApplicationExitInfo.REASON_EXIT_SELF -> "SELF_EXIT"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        else -> "OTHER"
    }
}
