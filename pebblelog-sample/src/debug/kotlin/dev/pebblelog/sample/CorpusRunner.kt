package dev.pebblelog.sample

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import dev.pebblelog.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CorpusRunner : Instrumentation() {
    private lateinit var run: String
    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        run = requireNotNull(arguments.getString("run")).also { require(it.matches(Regex("pb-corpus-[a-f0-9]{12}"))) }
        start()
    }

    private fun collect(id: String, format: ExportFormat): ExportResult {
        val done = CountDownLatch(1)
        var result: ExportResult? = null
        check(PebbleLog.exportLogs(targetContext, ExportConfig(process = targetContext.packageName, fileId = id, format = format)) {
            result = it
            done.countDown()
        } && done.await(15, TimeUnit.SECONDS))
        return requireNotNull(result)
    }

    override fun onStart() {
        val report = Bundle()
        try {
            val root = File(targetContext.filesDir, run)
            val process = targetContext.packageName
            val dir = File(targetContext.noBackupFilesDir, "pebblelog/p-" + process).apply { mkdirs() }
            val id = "000102030405060708090a0b0c0d0e0f"
            val stem = "pb-1700000000123-77-" + id
            val sealed = File(dir, "$stem.pblog")
            val active = File(dir, "$stem.active")
            val partial = File(dir, "$stem.partial.pblog")
            val config = PebbleLog.Config.Builder().setLogcatEnabled(false).setRetentionDays(36500).build()
            for (name in listOf("normal", "large", "truncated", "unknown", "checksum")) {
                val original = File(root, "$name.bin").readBytes()
                check(listOf(sealed, active, partial).none { it.exists() })
                try {
                    sealed.writeBytes(original)
                    val decoded = collect(id, ExportFormat.JSONL)
                    val coverage = decoded.segments.single()
                    val result = requireNotNull(decoded.file)
                    result.copyTo(File(root, "$name.jsonl"), overwrite = true)
                    result.delete()
                    val text = requireNotNull(collect(id, ExportFormat.TEXT).file)
                    text.copyTo(File(root, "$name.txt"), overwrite = true)
                    text.delete()
                    check(sealed.readBytes().contentEquals(original) && sealed.renameTo(active))
                    check(PebbleLog.init(targetContext, config) == PebbleLog.InitResult.ENGINE_NOT_READY)
                    val deadline = SystemClock.elapsedRealtime() + 5000
                    while (PebbleLog.getStatistics()?.recoveryFinished != true && SystemClock.elapsedRealtime() < deadline)
                        Thread.sleep(5)
                    check(PebbleLog.getStatistics()?.recoveryFinished == true)
                    val restored = when (coverage.diagnostic) {
                        "complete" -> sealed
                        "unknown_version" -> active
                        else -> partial
                    }
                    check(restored.readBytes().contentEquals(original))
                    check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
                    val summary = "diagnostic=" + coverage.diagnostic + " verified=" + coverage.verifiedBytes +
                        " size=" + coverage.observedBytes + " records=" + coverage.exportedRecords + " restored=" + restored.extension
                    File(root, "$name.report").writeText(summary)
                } finally {
                    sealed.delete()
                    active.delete()
                    partial.delete()
                }
            }
            report.putString("corpus", "PASS")
            finish(Activity.RESULT_OK, report)
        } catch (e: Throwable) {
            report.putString("corpus", e.stackTraceToString().take(1400))
            finish(Activity.RESULT_CANCELED, report)
        }
    }
}
