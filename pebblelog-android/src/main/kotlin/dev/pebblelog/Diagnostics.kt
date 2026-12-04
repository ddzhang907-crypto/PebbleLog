package dev.pebblelog

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import dev.pebblelog.internal.DiagnosticJournal
import dev.pebblelog.internal.MainWatchdog
import dev.pebblelog.internal.ExitHistoryJob
import java.io.PrintWriter
import java.io.Writer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class CaptureStatus { DISABLED, ACTIVE, UNAVAILABLE }
enum class ExitHistoryStatus { DISABLED, UNSUPPORTED, SECONDARY_PROCESS, RUNNING, COMPLETE, UNAVAILABLE }

object Diagnostics {
    @Volatile private var status = CaptureStatus.DISABLED
    @Volatile private var watchdogStatus = CaptureStatus.DISABLED
    @Volatile private var session: Capture? = null
    @JvmStatic
    fun export(context: Context, config: DiagnosticExportConfig, callback: DiagnosticExportCallback): Boolean =
        DiagnosticExporter.start(context.applicationContext, config, callback)

    @JvmStatic fun getExitHistoryStatus(): ExitHistoryStatus = ExitHistoryJob.state
    @JvmStatic fun getWatchdogStatus(): CaptureStatus = watchdogStatus
    @JvmStatic fun getCrashStatus(): CaptureStatus = status

    @Synchronized
    internal fun start(app: Context, options: PebbleLog.Options) {
        if (options.exitHistory) ExitHistoryJob.start(app, options.encryption, options.exitTrace)
        val crash = options.crashCapture
        val timeout = options.watchdogMillis
        if (!crash && timeout == 0L) return
        val previous = if (crash) Thread.getDefaultUncaughtExceptionHandler() else null
        status = if (crash) CaptureStatus.UNAVAILABLE else CaptureStatus.DISABLED
        watchdogStatus = if (timeout > 0) CaptureStatus.UNAVAILABLE else CaptureStatus.DISABLED
        if (previous == null && timeout == 0L) return
        try {
            val journal = DiagnosticJournal(app, options.encryption)
            val capture = try { Capture(journal, previous) } catch (e: Throwable) { journal.close(); throw e }
            try {
                if (previous != null) {
                    Thread.setDefaultUncaughtExceptionHandler(capture)
                    status = CaptureStatus.ACTIVE
                }
                session = capture
                if (timeout > 0) {
                    watchdogStatus = CaptureStatus.ACTIVE
                    capture.watchdog = MainWatchdog(journal, timeout) {
                        synchronized(this@Diagnostics) {
                            if (session === capture) watchdogStatus = CaptureStatus.UNAVAILABLE
                        }
                    }.apply { start() }
                }
            } catch (e: Throwable) {
                capture.stop()
                session = null
                throw e
            }
        } catch (_: Exception) { failed(crash, timeout) }
          catch (_: OutOfMemoryError) { failed(crash, timeout) }
    }

    private fun failed(crash: Boolean, timeout: Long) {
        if (crash) status = CaptureStatus.UNAVAILABLE
        if (timeout > 0) watchdogStatus = CaptureStatus.UNAVAILABLE
    }

    @Synchronized
    internal fun stop() {
        ExitHistoryJob.stop()
        session?.stop()
        session = null
        status = CaptureStatus.DISABLED
        watchdogStatus = CaptureStatus.DISABLED
    }

    private class Capture(val journal: DiagnosticJournal, val previous: Thread.UncaughtExceptionHandler?) :
        Thread.UncaughtExceptionHandler {
        var watchdog: MainWatchdog? = null
        private val thread = previous?.let { HandlerThread("PebbleLog-emergency").apply { start() } }
        private val worker = thread?.let { Handler(it.looper) }
        private val reporting = AtomicBoolean()
        @Volatile private var active = true

        override fun uncaughtException(thread: Thread, error: Throwable) {
            var owner = false
            try {
                owner = active && reporting.compareAndSet(false, true)
                if (owner) {
                    val done = CountDownLatch(1)
                    val time = System.currentTimeMillis()
                    if (worker?.post {
                        try {
                            val stack = BoundedStack()
                            try { error.printStackTrace(PrintWriter(stack)) } catch (_: StackLimit) { }
                            val entry = journal.event("JAVA_CRASH", time).put("thread", clean(thread.name.take(256)))
                                .put("threadId", thread.id).put("exception", error.javaClass.name)
                                .put("message", clean(error.message.orEmpty().take(4096))).put("stack", clean(stack.text.toString()))
                                .put("truncated", stack.truncated)
                            journal.record(entry)
                        } catch (_: Throwable) { /* The prior handler still owns process termination. */ }
                        finally { done.countDown() }
                    } == true) done.await(250, TimeUnit.MILLISECONDS)
                }
            } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
              catch (_: Throwable) { /* The crash handler must always chain. */ }
            finally {
                try { previous?.uncaughtException(thread, error) }
                finally { if (owner) reporting.set(false) }
            }
        }

        fun stop() {
            active = false
            if (Thread.getDefaultUncaughtExceptionHandler() === this) Thread.setDefaultUncaughtExceptionHandler(previous)
            watchdog?.stopChecking()
            if (worker?.post { journal.close(); thread?.quitSafely() } != true) journal.close()
        }
    }

    private val credential = Regex("(?i)(authorization|password|token|cookie|secret)\\s*[:=]\\s*[^\\r\\n,;]+")
    internal fun clean(value: String) = value.replace(credential) { it.groupValues[1] + "=[redacted]" }

    private class StackLimit : RuntimeException()
    private class BoundedStack : Writer() {
        val text = StringBuilder()
        var truncated = false
        override fun write(chars: CharArray, offset: Int, length: Int) {
            val count = minOf(length, 32768 - text.length)
            text.append(chars, offset, count)
            if (count != length) { truncated = true; throw StackLimit() }
        }
        override fun write(value: String, offset: Int, length: Int) {
            val count = minOf(length, 32768 - text.length)
            text.append(value, offset, offset + count)
            if (count != length) { truncated = true; throw StackLimit() }
        }
        override fun flush() = Unit
        override fun close() = Unit
    }
}
