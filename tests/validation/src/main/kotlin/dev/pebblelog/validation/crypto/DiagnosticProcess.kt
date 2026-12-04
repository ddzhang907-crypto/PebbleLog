package dev.pebblelog.validation.crypto

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import dev.pebblelog.*
import java.io.File

class PlainCrashProcess : DiagnosticProcess()
class EncryptedCrashProcess : DiagnosticProcess()

open class DiagnosticProcess : ContentProvider() {
    private val lifetime = android.os.Binder()
    override fun onCreate() = true
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    private fun watchdog(method: String): Bundle {
        val app = requireNotNull(context)
        when (method) {
            "watchdog-start" -> {
                val invalid = PebbleLog.Config.Builder().setWatchdogTimeoutMillis(499).build()
                check(PebbleLog.init(app, invalid) == PebbleLog.InitResult.INVALID_ARGUMENT)
                val config = PebbleLog.Config.Builder().setLogcatEnabled(false).setEncryptionEnabled(true)
                    .setWatchdogTimeoutMillis(600).build()
                check(PebbleLog.init(app, config) == PebbleLog.InitResult.ENGINE_NOT_READY)
                val limit = SystemClock.elapsedRealtime() + 10000
                while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY &&
                    SystemClock.elapsedRealtime() < limit) Thread.sleep(5)
                check(Diagnostics.getWatchdogStatus() == CaptureStatus.ACTIVE && Diagnostics.getCrashStatus() == CaptureStatus.DISABLED)
            }
            "watchdog-block" -> {
                val entered = java.util.concurrent.CountDownLatch(1)
                android.os.Handler(android.os.Looper.getMainLooper()).post { entered.countDown(); SystemClock.sleep(2400) }
                check(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
                check(LogAdmission.i("DiagFixture", "ordinary writer during main stall") == LogResult.ACCEPTED)
                check(PebbleLog.flush(true) == PebbleLog.OperationResult.COMPLETED)
            }
            "watchdog-stop" -> {
                check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
                check(Diagnostics.getWatchdogStatus() == CaptureStatus.DISABLED)
            }
            else -> error("Unknown watchdog operation")
        }
        return Bundle()
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = requireNotNull(context)
        val marker = requireNotNull(arg).also { require(it.matches(Regex("validation-[a-f0-9]{12}"))) }
        if (method == "recover") {
            val cfg = PebbleLog.Config.Builder().setEncryptionEnabled(true).build()
            check(PebbleLog.init(app, cfg) == PebbleLog.InitResult.ENGINE_NOT_READY)
            val until = SystemClock.elapsedRealtime() + 10000
            while (PebbleLog.getStatistics()?.recoveryFinished != true && SystemClock.elapsedRealtime() < until) Thread.sleep(5)
            check(PebbleLog.getStatistics()?.recoveryFinished == true)
            check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
            return Bundle()
        }
        if (method == "native-exit") {
            val pid = Process.myPid()
            Thread({ Thread.sleep(120); Process.sendSignal(pid, 6) }, "synthetic-native-exit").start()
            return Bundle().apply { putInt("pid", pid); putBinder("lifetime", lifetime) }
        }
        if (method.startsWith("watchdog-")) return watchdog(method)
        if (method == "history-secondary") {
            val cfg = PebbleLog.Config.Builder().setExitHistoryEnabled(true).setLogcatEnabled(false).build()
            check(PebbleLog.init(app, cfg) == PebbleLog.InitResult.ENGINE_NOT_READY)
            val until = SystemClock.elapsedRealtime() + 10000
            while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY &&
                SystemClock.elapsedRealtime() < until) Thread.sleep(5)
            return Bundle().apply { putString("state", Diagnostics.getExitHistoryStatus().name) }
        }
        val enabled = method != "off"
        val original = requireNotNull(Thread.getDefaultUncaughtExceptionHandler())
        val chain = Thread.UncaughtExceptionHandler { t, e ->
            File(app.filesDir, marker + "-" + method + ".chain").writeText("called")
            original.uncaughtException(t, e)
        }
        Thread.setDefaultUncaughtExceptionHandler(chain)
        val encrypted = method == "encrypted"
        val cfg = PebbleLog.Config.Builder().setEncryptionEnabled(encrypted).setLogcatEnabled(false)
            .setCrashCaptureEnabled(enabled).build()
        val init = PebbleLog.init(app, cfg)
        check(init == PebbleLog.InitResult.ENGINE_NOT_READY) { method + " init " + init }
        val limit = SystemClock.elapsedRealtime() + 10000
        while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY &&
            SystemClock.elapsedRealtime() < limit) Thread.sleep(5)
        check(PebbleLog.getInitializationResult() == PebbleLog.InitResult.READY)
        check(Diagnostics.getCrashStatus() == if (enabled) CaptureStatus.ACTIVE else CaptureStatus.DISABLED)
        check(LogAdmission.i("DiagPrior", marker + "/earlier") == LogResult.ACCEPTED)
        check(LogAdmission.i("DiagPrior", marker + "/" + method) == LogResult.ACCEPTED)
        check(PebbleLog.flush(true) == PebbleLog.OperationResult.COMPLETED)
        if (method == "restore") {
            val later = Thread.UncaughtExceptionHandler { t, e -> chain.uncaughtException(t, e) }
            Thread.setDefaultUncaughtExceptionHandler(later)
            check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
            check(Thread.getDefaultUncaughtExceptionHandler() === later)
            Thread.setDefaultUncaughtExceptionHandler(original)
        } else {
            Thread({
                Thread.sleep(100)
                throw IllegalStateException(marker + "/" + method + " token=synthetic-private", IllegalArgumentException("fixture cause"))
            }, "pebble-crash-fixture").start()
        }
        return Bundle().apply { putInt("pid", Process.myPid()); putBinder("lifetime", lifetime) }
    }
}
