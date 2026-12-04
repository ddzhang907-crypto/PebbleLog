package dev.pebblelog

import android.content.Context
import android.os.Looper
import dev.pebblelog.internal.StorageLease
import java.io.IOException
import java.io.OutputStream
import java.io.Writer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

data class SupportRequest @JvmOverloads constructor(
    val fromTime: Long = Long.MIN_VALUE, val toTime: Long = Long.MAX_VALUE,
    val process: String? = null, val includeDiagnostics: Boolean = false, val includeTraceData: Boolean = false
)
data class SupportResult(val status: ExportStatus, val records: Long, val events: Int, val gaps: Int)

/** Writes a ZIP on the caller's worker thread. The caller owns and closes the destination. */
object SupportBundle {
    @JvmStatic @Throws(IOException::class)
    fun write(context: Context, request: SupportRequest, destination: OutputStream): SupportResult {
        require(request.fromTime <= request.toTime && request.process?.isBlank() != true)
        require(!request.includeTraceData || request.includeDiagnostics)
        check(Looper.myLooper() != Looper.getMainLooper()) { "worker_thread_required" }
        val app = context.applicationContext
        try {
            val lease = StorageLease.export(app) ?: throw IOException("export_lock_failed")
            return lease.use { writeZip(app, request, destination) }
        } catch (e: LinkageError) {
            throw IOException("native_unavailable", e)
        }
    }

    private fun writeZip(app: Context, req: SupportRequest, destination: OutputStream): SupportResult {
        val callerOwned = object : OutputStream() {
            override fun write(value: Int) = destination.write(value)
            override fun write(bytes: ByteArray, off: Int, len: Int) = destination.write(bytes, off, len)
            override fun flush() = destination.flush()
        }
        ZipOutputStream(callerOwned.buffered()).use { zip ->
            var earliest = Long.MAX_VALUE
            var latest = Long.MIN_VALUE
            val segments = zip.entry("logs.jsonl") { writer ->
                Exporter.visitTimedRows(Exporter.sourceRoot(app), ExportConfig(req.fromTime, req.toTime, req.process)) { row, time ->
                    writer.append(row).append('\n')
                    earliest = minOf(earliest, time)
                    latest = maxOf(latest, time)
                }
            }
            val diagnostics = if (req.includeDiagnostics) zip.entry("diagnostics.jsonl") { writer ->
                val config = DiagnosticExportConfig(req.process, fromTime = req.fromTime, toTime = req.toTime,
                    maxEvents = 64, maxContextRecords = 0, includeTraceData = req.includeTraceData)
                DiagnosticExporter.writeRows(app, config) { writer.append(it).append('\n') }
            } else null
            val gaps = segments.count { it.diagnostic != "complete" } +
                (diagnostics?.issues?.size ?: 0) + (diagnostics?.omittedEvents ?: 0)
            val records = segments.sumOf { it.exportedRecords }
            val result = SupportResult(if (gaps == 0) ExportStatus.COMPLETE else ExportStatus.PARTIAL,
                records, diagnostics?.exportedEvents ?: 0, gaps)
            val manifest = JSONObject().put("schema", 1).put("sdk", PebbleLog.getVersion())
                .put("fromTime", req.fromTime).put("toTime", req.toTime).put("process", req.process ?: JSONObject.NULL)
                .put("includeDiagnostics", req.includeDiagnostics).put("includeTraceData", req.includeTraceData)
                .put("status", result.status.name).put("records", records).put("events", result.events).put("gaps", gaps)
                .put("earliestLogMillis", if (records == 0L) JSONObject.NULL else earliest)
                .put("latestLogMillis", if (records == 0L) JSONObject.NULL else latest)
                .put("segments", JSONArray(segments.map {
                    JSONObject().put("process", it.process).put("fileId", it.fileId).put("reason", it.diagnostic)
                        .put("verifiedBytes", it.verifiedBytes).put("observedBytes", it.observedBytes)
                        .put("firstSequence", it.firstSequence).put("lastSequence", it.lastSequence)
                        .put("exportedRecords", it.exportedRecords)
                })).put("omittedEvents", diagnostics?.omittedEvents ?: 0)
                .put("diagnosticIssues", JSONArray(diagnostics?.issues.orEmpty().map {
                    JSONObject().put("file", it.fileName).put("reason", it.reason)
                }))
            zip.entry("coverage.json") { it.write(manifest.toString()) }
            return result
        }
    }

    private fun <T> ZipOutputStream.entry(name: String, body: (Writer) -> T): T {
        putNextEntry(ZipEntry(name))
        val writer = bufferedWriter(Charsets.UTF_8)
        val result = body(writer)
        writer.flush()
        closeEntry()
        return result
    }
}
