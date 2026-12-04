package dev.pebblelog.validation.crypto

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import dev.pebblelog.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject

class CryptoRunner : Instrumentation() {
    private lateinit var phase: String
    private lateinit var run: String
    private val process get() = targetContext.packageName
    private val dir get() = File(targetContext.noBackupFilesDir, "pebblelog/p-" + process)
    private val inventory get() = File(targetContext.filesDir, run + ".names")

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        phase = requireNotNull(arguments.getString("phase"))
        run = requireNotNull(arguments.getString("run")).also { require(it.matches(Regex("validation-[0-9a-f]{12}"))) }
        start()
    }

    private fun message(compressed: Boolean, index: Int): String {
        val payload = if (compressed) "日志🪨".repeat(11000) else {
            val bytes = ByteArray(86_000).also(Random(index.toLong())::nextBytes)
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
        return run + "/private/" + index + "/" + payload
    }

    private fun open(compressed: Boolean) {
        val cfg = PebbleLog.Config.Builder().setEncryptionEnabled(true).setCompressionEnabled(compressed)
            .setLogcatEnabled(true).setMaxFileSize(340000).build()
        check(PebbleLog.init(targetContext, cfg) == PebbleLog.InitResult.ENGINE_NOT_READY)
        val until = SystemClock.elapsedRealtime() + 10000
        while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY &&
            SystemClock.elapsedRealtime() < until) Thread.sleep(5)
        check(PebbleLog.getInitializationResult() == PebbleLog.InitResult.READY) { "open " + PebbleLog.getInitializationResult() }
    }

    private fun create() {
        android.util.Log.i("PebbleSec", run + "/control")
        val names = mutableListOf<String>()
        for (compressed in listOf(false, true)) {
            val before = dir.listFiles()?.toSet().orEmpty()
            open(compressed)
            for (index in 0..3) {
                check(Log.i("PebbleSec", message(compressed, index)) == LogResult.ACCEPTED)
                check(PebbleLog.flush(true) == PebbleLog.OperationResult.COMPLETED) { "flush " + index }
            }
            check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
            val fresh = dir.listFiles()!!.filter { it !in before && it.extension == "pblog" }
            check(if (compressed) fresh.size == 1 else fresh.size >= 2)
            names += fresh.map { it.name }
        }
        inventory.writeText(names.joinToString("\n"))
    }

    private fun export(file: File): ExportResult {
        val id = file.name.removeSuffix(".pblog").substringAfterLast('-')
        val done = CountDownLatch(1)
        var got: ExportResult? = null
        check(PebbleLog.exportLogs(targetContext, ExportConfig(process = process, fileId = id)) {
            got = it
            done.countDown()
        } && done.await(15, TimeUnit.SECONDS))
        return requireNotNull(got)
    }

    private fun checkFiles(report: Bundle) {
        val nonceSet = mutableSetOf<String>()
        val counts = mutableMapOf(false to 0, true to 0)
        for (name in inventory.readLines()) {
            val file = File(dir, name)
            val bytes = file.readBytes()
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            check(data.getShort(4).toInt() == 2 && data.getShort(62).toInt() == 76)
            val feature = data.getInt(12)
            check(feature in 2..3)
            val compressed = feature == 3
            val keyOffset = 64 + data.getShort(60)
            var frame = data.getShort(6).toInt()
            while (frame < bytes.size) {
                check(data.getInt(frame + 24) == feature && data.getShort(frame + 6).toInt() == 52)
                val identity = bytes.copyOfRange(keyOffset, keyOffset + 16) + bytes.copyOfRange(frame + 40, frame + 52)
                check(nonceSet.add(Base64.encodeToString(identity, Base64.NO_WRAP)))
                frame += 52 + data.getInt(frame + 32) + 8
            }
            check(frame == bytes.size && !String(bytes, Charsets.ISO_8859_1).contains(run + "/private/"))
            val result = export(file)
            check(result.status == ExportStatus.COMPLETE) { result.segments.toString() }
            val output = requireNotNull(result.file)
            output.forEachLine { text ->
                val row = JSONObject(text)
                val index = row.getLong("sequence").toInt() - 1
                check(index in 0..3 && row.getString("message") == message(compressed, index))
                counts[compressed] = counts.getValue(compressed) + 1
            }
            check(output.delete())
            if (compressed) report.putString("sample", Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
        check(counts.values.all { it == 4 } && nonceSet.size == 8)
    }

    override fun onStart() {
        val report = Bundle()
        try {
            when (phase) {
                "create" -> create()
                "read" -> checkFiles(report)
                else -> error("Unknown phase")
            }
            report.putString("frames", "PASS")
            finish(Activity.RESULT_OK, report)
        } catch (e: Throwable) {
            report.putString("frames", e.stackTraceToString().take(1600))
            finish(Activity.RESULT_CANCELED, report)
        }
    }
}
