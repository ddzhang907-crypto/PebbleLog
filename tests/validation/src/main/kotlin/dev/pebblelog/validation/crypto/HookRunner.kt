package dev.pebblelog.validation.crypto

import android.app.Activity
import android.app.Instrumentation
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import dev.pebblelog.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject

class HookRunner : Instrumentation() {
    private lateinit var phase: String
    private lateinit var run: String
    private val tag = "PebbleHook"
    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        phase = requireNotNull(arguments.getString("phase"))
        run = requireNotNull(arguments.getString("run"))
        start()
    }

    private fun open(capture: Boolean, queueBytes: Int = 4 * 1024 * 1024) {
        val cfg = PebbleLog.Config.Builder().setMinLevel(8).setTagLevel(tag, Log.INFO)
            .setLiblogHookEnabled(capture).setQueueMaxBytes(queueBytes).build()
        check(PebbleLog.init(targetContext, cfg) == PebbleLog.InitResult.ENGINE_NOT_READY)
        val end = SystemClock.elapsedRealtime() + 10000
        while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY &&
               SystemClock.elapsedRealtime() < end) Thread.sleep(5)
        check(PebbleLog.getInitializationResult() == PebbleLog.InitResult.READY)
        while (PebbleLog.getStatistics()?.recoveryFinished == false && SystemClock.elapsedRealtime() < end) Thread.sleep(5)
    }

    private fun records(): List<JSONObject> {
        val done = CountDownLatch(1)
        var result: ExportResult? = null
        check(PebbleLog.exportLogs(targetContext, ExportConfig(process = targetContext.packageName)) {
            result = it
            done.countDown()
        })
        check(done.await(30, TimeUnit.SECONDS))
        val file = requireNotNull(result?.file)
        return try {
            file.useLines { lines -> lines.map(::JSONObject).filter {
                it.getString("tag") == tag && it.getString("message").startsWith(run + "/")
            }.toList() }
        } finally { check(file.delete()) }
    }

    private fun capture() {
        open(false)
        check(LogcatHook.getStatus() == LogcatHook.Status.DISABLED)
        android.util.Log.i(tag, run + "/off")
        check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
        open(true)
        val supported = Build.VERSION.SDK_INT >= 30
        check(LogcatHook.getStatus() == if (supported) LogcatHook.Status.INSTALLED else LogcatHook.Status.UNSUPPORTED)
        android.util.Log.i(tag, run + "/java-日志🪨")
        check(LiblogProbe.emit(run + "/ndk", false) > 0)
        check(LogAdmission.i(tag, run + "/sdk") == LogResult.ACCEPTED)
        check(LiblogProbe.emit(run + "/c", true) == LogResult.ACCEPTED)
        check(LogcatHook.setEnabled(false) == LogcatHook.Status.DISABLED)
        android.util.Log.i(tag, run + "/disabled")
        check(PebbleLog.flush(true) == PebbleLog.OperationResult.COMPLETED)
        val rows = records()
        val expected = mutableMapOf("/sdk" to 1, "/c" to 2)
        if (supported) expected.putAll(mapOf("/java-日志🪨" to 3, "/ndk" to 3))
        val found = rows.map { it.getString("message").removePrefix(run) to it.getInt("source") }
        check(found.size == expected.size && found.toMap() == expected) { "file records " + found }
        check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
    }

    private fun conflict(translated: Boolean) {
        open(true)
        if (Build.VERSION.SDK_INT < 30) {
            check(LogcatHook.probe() == LogcatHook.Probe.UNSUPPORTED)
        } else {
            val before = requireNotNull(LogcatHook.getStatistics())
            check(LogcatHook.probe() == if (translated) LogcatHook.Probe.NOT_OBSERVED else LogcatHook.Probe.OBSERVED)
            check(requireNotNull(LogcatHook.getStatistics()).accepted == before.accepted)
            check(LiblogProbe.emit(run + "/before", false) > 0)
            check(LiblogProbe.takeLogger())
            check(LogcatHook.probe() == LogcatHook.Probe.NOT_OBSERVED)
            check(LiblogProbe.emit(run + "/after", false) > 0)
            check(LogcatHook.setEnabled(false) == LogcatHook.Status.DISABLED)
            check(LogcatHook.probe() == LogcatHook.Probe.DISABLED)
            check(LogcatHook.setEnabled(true) == LogcatHook.Status.INSTALLED)
            check(LogcatHook.probe() == LogcatHook.Probe.NOT_OBSERVED)
            check(LogAdmission.i(tag, run + "/independent") == LogResult.ACCEPTED)
            check(PebbleLog.flush(true) == PebbleLog.OperationResult.COMPLETED)
            val found = records().associate { it.getString("message").removePrefix(run) to it.getInt("source") }
            check(found == mapOf("/before" to 3, "/independent" to 1)) { found.toString() }
        }
        check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
        if (Build.VERSION.SDK_INT >= 30) {
            val count = LiblogProbe.received()
            check(count >= 2 && LiblogProbe.emit(run + "/closed", false) > 0 && LiblogProbe.received() == count + 1)
        }
    }

    private fun metrics() {
        open(true)
        val before = requireNotNull(LogcatHook.getStatistics())
        check(LiblogProbe.emit(run + "/external", false) > 0)
        check(LogAdmission.i(tag, run + "/sdk") == LogResult.ACCEPTED)
        check(LiblogProbe.emit(run + "/c", true) == LogResult.ACCEPTED)
        android.util.Log.i("PebbleHookSkip", run + "/filtered")
        android.util.Log.i("z".repeat(129), "synthetic")
        val long = run + "/long/" + "A".repeat(9000)
        check(LiblogProbe.emit(long, false) > 0)
        check(PebbleLog.flush(true) == PebbleLog.OperationResult.COMPLETED)
        val after = requireNotNull(LogcatHook.getStatistics())
        check(after.accepted - before.accepted == 2L && after.skipped - before.skipped == 2L &&
            after.filtered > before.filtered && after.invalid > before.invalid && after.truncated - before.truncated == 1L) {
            "before=" + before + " after=" + after
        }
        val rows = records()
        check(rows.size == 4)
        val clipped = rows.single { it.getString("message").startsWith(run + "/long/") }
        check(clipped.getInt("source") == 3 && clipped.getInt("flags") and 1 == 1 &&
              clipped.getString("message") == long.take(8192))
        check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
        open(true, 1)
        val a = requireNotNull(LogcatHook.getStatistics())
        repeat(12) { check(LiblogProbe.emit(run + "/pressure/" + it, false) > 0) }
        val b = requireNotNull(LogcatHook.getStatistics())
        check(b.dropped - a.dropped == 12L && b.accepted == a.accepted)
        check(records().none { it.getString("message").startsWith(run + "/pressure/") })
        check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
    }

    override fun onStart() {
        val result = Bundle()
        try {
            when (phase) {
                "capture" -> capture()
                "metrics" -> metrics()
                "conflict", "translated" -> conflict(phase == "translated")
                else -> error("Unknown phase")
            }
            result.putString("hook", "PASS")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("hook", e.stackTraceToString().take(1800))
            finish(Activity.RESULT_CANCELED, result)
        }
    }
}
