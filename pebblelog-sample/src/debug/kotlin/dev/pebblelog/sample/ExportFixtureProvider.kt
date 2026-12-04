package dev.pebblelog.sample

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import dev.pebblelog.LogAdmission
import dev.pebblelog.LogResult
import dev.pebblelog.PebbleLog
import java.util.concurrent.atomic.AtomicBoolean

class ExportFixtureProvider : ContentProvider() {
    private val writing = AtomicBoolean()
    private var worker: Thread? = null

    override fun onCreate() = true
    @Synchronized override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val info = Bundle()
        when (method) {
            "start" -> {
                val config = PebbleLog.Config.Builder().setMaxFileSize(350 * 1024).setLogcatEnabled(false).build()
                PebbleLog.init(requireNotNull(context), config)
                val end = SystemClock.elapsedRealtime() + 5000
                while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY &&
                    SystemClock.elapsedRealtime() < end) Thread.sleep(5)
                val prefix = requireNotNull(arg)
                check(LogAdmission.i("foreign-sealed", prefix + "a".repeat(200 * 1024)) == LogResult.ACCEPTED)
                check(LogAdmission.i("foreign-active", prefix + "b".repeat(200 * 1024)) == LogResult.ACCEPTED)
                check(PebbleLog.flush(true) == PebbleLog.OperationResult.COMPLETED)
                writing.set(true)
                worker = Thread({
                    while (writing.get()) {
                        LogAdmission.i("foreign-tick", prefix)
                        Thread.sleep(10)
                    }
                }, "fixture-writer").apply { start() }
                info.putInt("pid", Process.myPid())
            }
            "stop" -> {
                writing.set(false)
                worker?.join(2000)
                check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
            }
        }
        return info
    }
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int = 0
}
