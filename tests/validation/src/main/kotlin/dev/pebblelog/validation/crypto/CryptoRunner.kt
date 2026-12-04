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

    private fun open(compressed: Boolean, encrypted: Boolean = true, benchmark: Boolean = false) {
        val cfg = PebbleLog.Config.Builder().setEncryptionEnabled(encrypted).setCompressionEnabled(compressed)
            .setLogcatEnabled(encrypted && !benchmark).setMaxFileSize(if (benchmark) 8 * 1024 * 1024 else 340000)
            .setQueueMaxRecords(if (benchmark) 32768 else 8192)
            .setQueueMaxBytes(if (benchmark) 16 * 1024 * 1024 else 4 * 1024 * 1024).build()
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
                check(LogAdmission.i("PebbleSec", message(compressed, index)) == LogResult.ACCEPTED)
                check(PebbleLog.flush(true) == PebbleLog.OperationResult.COMPLETED) { "flush " + index }
            }
            check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
            val fresh = dir.listFiles()!!.filter { it !in before && it.extension == "pblog" }
            check(if (compressed) fresh.size == 1 else fresh.size >= 2)
            names += fresh.map { it.name }
        }
        inventory.writeText(names.joinToString("\n"))
    }

    private fun export(file: File, format: ExportFormat = ExportFormat.JSONL): ExportResult {
        val id = file.name.removeSuffix(".pblog").substringAfterLast('-')
        return request(ExportConfig(process = process, fileId = id, format = format))
    }

    private fun request(config: ExportConfig): ExportResult {
        val done = CountDownLatch(1)
        var got: ExportResult? = null
        check(PebbleLog.exportLogs(targetContext, config) {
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

    private fun compatibility() {
        val selected = inventory.readLines().map { File(dir, it) }
        val encrypted = selected.single { ByteBuffer.wrap(it.readBytes()).order(ByteOrder.LITTLE_ENDIAN).getInt(12) == 3 }
        val original = encrypted.readBytes()
        fun opaque() {
            val result = export(encrypted, ExportFormat.ENCRYPTED_ORIGINAL)
            check(result.status == ExportStatus.COMPLETE && result.segments.single().diagnostic == "copied_encrypted")
            val copy = requireNotNull(result.file)
            check(copy.readBytes().contentEquals(original) && copy.delete())
        }
        opaque()
        val plain = mutableListOf<File>()
        for (compress in listOf(false, true)) {
            val before = dir.listFiles()!!.toSet()
            open(compress, false)
            check(LogAdmission.i("format-mix", run + "/plain/" + compress) == LogResult.ACCEPTED)
            check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
            val file = dir.listFiles()!!.single { it !in before && it.extension == "pblog" }
            plain += file
            val raw = export(file, ExportFormat.ENCRYPTED_ORIGINAL)
            check(raw.status == ExportStatus.PARTIAL && raw.file == null && raw.segments.single().diagnostic == "not_encrypted")
        }
        val mixed = request(ExportConfig(process = process))
        val expected = (selected + plain).map { it.name.removeSuffix(".pblog").substringAfterLast('-') }.toSet()
        val covered = mixed.segments.filter { it.fileId in expected }
        check(covered.size == expected.size && covered.all { it.diagnostic == "complete" } && covered.sumOf { it.exportedRecords } == 10L)
        check(requireNotNull(mixed.file).delete())
        check(request(ExportConfig(format = ExportFormat.ENCRYPTED_ORIGINAL)).status == ExportStatus.INVALID_REQUEST)

        check(process == "dev.pebblelog.validation.crypto")
        java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry("dev.pebblelog.frame-master.v1") }
        fun loss(reason: String) {
            val result = export(encrypted)
            val report = result.segments.single()
            check(result.status == ExportStatus.PARTIAL && report.diagnostic == reason && report.exportedRecords == 0L)
            val file = requireNotNull(result.file)
            check(file.length() == 0L && file.delete())
        }
        loss("key_missing")
        opaque()
        val active = File(dir, encrypted.name.removeSuffix(".pblog") + ".active")
        check(encrypted.renameTo(active))
        try {
            val rejected = export(encrypted, ExportFormat.ENCRYPTED_ORIGINAL)
            check(rejected.file == null && rejected.segments.single().diagnostic == "not_sealed")
            open(false, false)
            val until = SystemClock.elapsedRealtime() + 10000
            while (PebbleLog.getStatistics()?.recoveryFinished != true && SystemClock.elapsedRealtime() < until) Thread.sleep(5)
            check(PebbleLog.getStatistics()!!.recoveryErrors > 0 && active.readBytes().contentEquals(original))
            check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
        } finally { check(active.renameTo(encrypted)) }
        open(true)
        check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
        loss("key_rejected")
        opaque()
    }

    private fun security() {
        val file = inventory.readLines().map { File(dir, it) }.single {
            ByteBuffer.wrap(it.readBytes()).order(ByteOrder.LITTLE_ENDIAN).getInt(12) == 3
        }
        val original = file.readBytes()
        fun buffer(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val head = buffer(original).getShort(6).toInt()
        val second = head + 52 + buffer(original).getInt(head + 32) + 8
        fun crc(bytes: ByteArray, from: Int, limit: Int) {
            var value = -1
            for (i in from until limit) {
                value = value xor (bytes[i].toInt() and 255)
                repeat(8) { value = (value ushr 1) xor (if (value and 1 != 0) 0x82f63b78.toInt() else 0) }
            }
            buffer(bytes).putInt(limit, value.inv())
        }
        fun rejected(target: File, reason: String, records: Long, verified: Int) {
            val result = export(target)
            val range = result.segments.single()
            check(result.status == ExportStatus.PARTIAL && range.diagnostic == reason &&
                range.exportedRecords == records && range.verifiedBytes == verified.toLong()) { range.toString() }
            val output = requireNotNull(result.file)
            check(output.useLines { it.count().toLong() } == records && output.delete())
        }
        try {
            val altered = original.clone()
            val tail = second + 52 + buffer(original).getInt(second + 32)
            altered[tail - 1] = (altered[tail - 1].toInt() xor 1).toByte()
            crc(altered, second, tail)
            file.writeBytes(altered)
            rejected(file, "authentication_failed", 1, second)
            file.writeBytes(original.copyOfRange(0, second) + original.copyOfRange(head, second))
            rejected(file, "bad_sequence", 1, second)
        } finally { file.writeBytes(original) }
        val header = original.clone()
        header[16] = (header[16].toInt() xor 1).toByte()
        crc(header, 0, head - 4)
        val id = header.copyOfRange(16, 32).joinToString("") { "%02x".format(it.toInt() and 255) }
        val other = File(dir, file.name.substringBeforeLast('-') + "-" + id + ".pblog")
        check(other.createNewFile())
        try {
            other.writeBytes(header)
            rejected(other, "authentication_failed", 0, head)
        } finally { check(other.delete()) }

        val guard = File(targetContext.noBackupFilesDir, ".pebblelog-keystore.lock")
        val saved = File(targetContext.noBackupFilesDir, run + ".lock")
        check(guard.renameTo(saved))
        try {
            check(guard.mkdir())
            val cfg = PebbleLog.Config.Builder().setEncryptionEnabled(true).setLogcatEnabled(true).build()
            check(PebbleLog.init(targetContext, cfg) == PebbleLog.InitResult.ENGINE_NOT_READY)
            val deadline = SystemClock.elapsedRealtime() + 10000
            while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY &&
                SystemClock.elapsedRealtime() < deadline) Thread.sleep(5)
            check(PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENCRYPTION_UNAVAILABLE)
            check(LogAdmission.e("PebbleSec", run + "/private/failed-open") == LogResult.UNAVAILABLE)
            check(PebbleLog.getStatistics()?.lastEncryptionError == "key_unavailable")
            PebbleLog.close()
        } finally { check(guard.delete() && saved.renameTo(guard)) }
    }

    private fun diskBudget() {
        val app = targetContext
        val previous = requireNotNull(PebbleLog.getStorageUsage(app)).budget
        val old = dir.listFiles()?.toSet().orEmpty()
        val cache = File(app.cacheDir, "pebblelog-exports").apply { mkdirs() }
        val expired = File(cache, "pb-diag-" + java.util.UUID.randomUUID() + ".jsonl")
        val unrelated = File(cache, run + ".host")
        try {
            check(PebbleLog.setStorageBudget(app, previous.copy(exportBytes = 512)))
            check(!PebbleLog.setStorageBudget(app, previous.copy(damagedBytes = -1)))
            check(PebbleLog.getStorageUsage(app)?.budget?.exportBytes == 512L)
            check(expired.createNewFile()) // A successful empty export still consumes one cache slot.
            check(expired.setLastModified(1000))
            unrelated.writeText("host")
            open(false, false)
            check(!expired.exists() && unrelated.readText() == "host")
            check(LogAdmission.i("Budget", "a".repeat(8192)) == LogResult.ACCEPTED)
            check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
            val source = dir.listFiles()!!.single { it !in old && it.name.endsWith(".pblog") }
            val orig = source.readBytes()
            val denied = export(source)
            check(denied.status == ExportStatus.IO_ERROR && denied.file == null &&
                denied.segments.single().diagnostic == "export_limit") { denied.toString() }
            check(source.readBytes().contentEquals(orig))
            check(PebbleLog.getStorageUsage(app)?.lastOperation == StorageLimit.EXPORT_LIMIT)
            check(PebbleLog.setStorageBudget(app, previous))
            val complete = export(source)
            check(complete.status == ExportStatus.COMPLETE && complete.segments.single().exportedRecords == 1L)
            check(requireNotNull(complete.file).delete())
        } finally {
            PebbleLog.close()
            check(PebbleLog.setStorageBudget(app, previous))
            unrelated.delete()
            expired.delete()
        }
    }

    private fun benchmark(report: Bundle) {
        val random = Random(202605L)
        val messages = Array(12000) { i ->
            if (i % 2 == 0) "synthetic-event ".repeat(24) else
                Base64.encodeToString(ByteArray(288).also(random::nextBytes), Base64.NO_WRAP)
        }
        val metrics = org.json.JSONArray()
        for (encrypted in listOf(false, true)) for (compressed in listOf(false, true)) {
            val before = dir.listFiles()?.toSet().orEmpty()
            open(compressed, encrypted, true)
            val start = SystemClock.elapsedRealtimeNanos()
            val cpu = android.os.Process.getElapsedCpuTime()
            for (text in messages) check(LogAdmission.i("PbCodecBench", text) == LogResult.ACCEPTED)
            check(PebbleLog.flush(true, 30000) == PebbleLog.OperationResult.COMPLETED)
            val millis = (SystemClock.elapsedRealtimeNanos() - start) / 1000000.0
            val cpuMillis = android.os.Process.getElapsedCpuTime() - cpu
            val stats = requireNotNull(PebbleLog.getStatistics())
            check(stats.lastSynced == messages.size.toLong() && stats.queueFull(Log.INFO) == 0L)
            check((stats.compressionNanos > 0) == compressed && (stats.encryptionNanos > 0) == encrypted)
            check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
            val fresh = dir.listFiles()!!.filter { it.extension == "pblog" && it !in before }
            val decoded = fresh.sumOf {
                val out = export(it)
                check(out.status == ExportStatus.COMPLETE && requireNotNull(out.file).delete())
                out.segments.single().exportedRecords
            }
            check(decoded == messages.size.toLong())
            metrics.put(JSONObject().put("lz4", compressed).put("aes", encrypted).put("records", decoded)
                .put("wall_ms", millis).put("process_cpu_ms", cpuMillis).put("bytes", fresh.sumOf { it.length() })
                .put("lz4_ms", stats.compressionNanos / 1000000.0).put("aead_ms", stats.encryptionNanos / 1000000.0))
        }
        report.putString("metrics", metrics.toString())
    }

    override fun onStart() {
        val report = Bundle()
        try {
            when (phase) {
                "create" -> create()
                "read" -> checkFiles(report)
                "compat" -> compatibility()
                "security" -> security()
                "bench" -> benchmark(report)
                "budget" -> diskBudget()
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
