package dev.pebblelog.internal

import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class MainWatchdog(private val journal: DiagnosticJournal, private val timeout: Long, private val failed: () -> Unit) : Thread("PebbleLog-watchdog") {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = true
    @Volatile private var pulse: Runnable? = null

    fun stopChecking() {
        running = false
        pulse?.let(main::removeCallbacks)
        interrupt()
    }

    override fun run() {
        try {
            while (running) {
                val ack = CountDownLatch(1)
                val callback = Runnable { ack.countDown() }
                pulse = callback
                val begin = SystemClock.uptimeMillis()
                if (!main.post(callback)) return
                if (!ack.await(timeout, TimeUnit.MILLISECONDS) && running && ack.count != 0L) {
                    val id = UUID.randomUUID().toString()
                    val report = SystemClock.uptimeMillis() - begin >= timeout && !Debug.isDebuggerConnected() && !Debug.waitingForDebugger()
                    if (report) {
                        val stack = main.looper.thread.stackTrace.take(128).joinToString("\n").take(32768)
                        journal.record(journal.event("SUSPECTED_ANR").put("episode", id).put("thresholdMs", timeout)
                            .put("elapsedMs", SystemClock.uptimeMillis() - begin).put("mainStack", stack))
                    }
                    while (running && !ack.await(timeout, TimeUnit.MILLISECONDS)) { /* One event per blocked heartbeat. */ }
                    if (report && running) journal.record(journal.event("MAIN_RESPONSIVE").put("episode", id)
                        .put("elapsedMs", SystemClock.uptimeMillis() - begin))
                }
                pulse = null
                if (running) sleep(minOf(1000L, timeout / 2))
            }
        } catch (_: InterruptedException) { interrupt() }
          catch (_: Exception) { if (running) failed() }
          catch (_: OutOfMemoryError) { if (running) failed() }
        finally { pulse?.let(main::removeCallbacks) }
    }
}
