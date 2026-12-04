package dev.pebblelog

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import dev.pebblelog.internal.DiagnosticJournal
import java.io.PrintWriter
import java.io.Writer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class CaptureStatus { DISABLED, ACTIVE, UNAVAILABLE }

object Diagnostics {
    @Volatile private var status = CaptureStatus.DISABLED
    private var session: Capture? = null
    @JvmStatic fun getCrashStatus(): CaptureStatus = status

    @Synchronized
    internal fun start(app: Context, options: PebbleLog.Options) {
        if (!options.crashCapture) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous == null) { status = CaptureStatus.UNAVAILABLE; return }
        try {
            val journal = DiagnosticJournal(app, options.encryption)
            val capture = try { Capture(journal, previous) } catch (e: Throwable) { journal.close(); throw e }
            try {
                Thread.setDefaultUncaughtExceptionHandler(capture)
                session = capture
                status = CaptureStatus.ACTIVE
            } catch (e: Throwable) {
                capture.stop()
                throw e
            }
        } catch (_: Exception) { status = CaptureStatus.UNAVAILABLE }
          catch (_: OutOfMemoryError) { status = CaptureStatus.UNAVAILABLE }
    }

    @Synchronized
    internal fun stop() {
        session?.stop()
        session = null
        status = CaptureStatus.DISABLED
    }

    private class Capture(val journal: DiagnosticJournal, val previous: Thread.UncaughtExceptionHandler) :
        Thread.UncaughtExceptionHandler {
        private val thread = HandlerThread("PebbleLog-emergency").apply { start() }
        private val worker = Handler(thread.looper)
        private val reporting = AtomicBoolean()
        @Volatile private var active = true

        override fun uncaughtException(thread: Thread, error: Throwable) {
            var owner = false
            try {
                owner = active && reporting.compareAndSet(false, true)
                if (owner) {
                    val done = CountDownLatch(1)
                    val time = System.currentTimeMillis()
                    if (worker.post {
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
                    }) done.await(250, TimeUnit.MILLISECONDS)
                }
            } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
              catch (_: Throwable) { /* The crash handler must always chain. */ }
            finally {
                try { previous.uncaughtException(thread, error) }
                finally { if (owner) reporting.set(false) }
            }
        }

        fun stop() {
            active = false
            if (Thread.getDefaultUncaughtExceptionHandler() === this) Thread.setDefaultUncaughtExceptionHandler(previous)
            worker.post { journal.close(); thread.quitSafely() }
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
