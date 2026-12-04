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
    private lateinit var run: String
    private val tag = "PebbleHook"
    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        run = requireNotNull(arguments.getString("run"))
        start()
    }

    private fun open(capture: Boolean) {
        val cfg = PebbleLog.Config.Builder().setMinLevel(8).setTagLevel(tag, Log.INFO)
            .setLiblogHookEnabled(capture).build()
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
        check(Log.i(tag, run + "/sdk") == LogResult.ACCEPTED)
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

    override fun onStart() {
        val result = Bundle()
        try {
            capture()
            result.putString("hook", "PASS")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("hook", e.stackTraceToString().take(1800))
            finish(Activity.RESULT_CANCELED, result)
        }
    }
}
