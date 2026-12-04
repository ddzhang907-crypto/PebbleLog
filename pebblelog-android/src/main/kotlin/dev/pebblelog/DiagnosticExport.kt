package dev.pebblelog

import android.content.Context
import dev.pebblelog.internal.DiagnosticJournal
import dev.pebblelog.internal.FrameKeyException
import dev.pebblelog.internal.StorageLease
import dev.pebblelog.internal.BudgetOutput
import java.io.File
import java.io.IOException
import java.util.PriorityQueue
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

data class DiagnosticExportConfig @JvmOverloads constructor(
    val process: String? = null, val pid: Int? = null,
    val fromTime: Long = Long.MIN_VALUE, val toTime: Long = Long.MAX_VALUE,
    val maxEvents: Int = 16, val precedingMillis: Long = 60000, val maxContextRecords: Int = 16,
    val includeTraceData: Boolean = false
)

data class DiagnosticIssue(val fileName: String?, val reason: String)
data class DiagnosticExportResult(val status: ExportStatus, val file: File?, val exportedEvents: Int = 0,
    val omittedEvents: Int = 0, val issues: List<DiagnosticIssue> = emptyList())
fun interface DiagnosticExportCallback { fun onComplete(result: DiagnosticExportResult) }

internal object DiagnosticExporter {
    private val busy = AtomicBoolean()
    private val order = compareBy<JSONObject>({ it.getLong("wallMillis") }, { it.getLong("sequence") }, { it.getString("fileId") })

    fun start(app: Context, cfg: DiagnosticExportConfig, callback: DiagnosticExportCallback): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        try {
            Thread({
                val result = try {
                    StorageLease.export(app)?.use { export(app, cfg) }
                        ?: DiagnosticExportResult(ExportStatus.IO_ERROR, null,
                            issues = listOf(DiagnosticIssue(null, "export_lock_failed")))
                }
                    catch (_: LinkageError) { DiagnosticExportResult(ExportStatus.NATIVE_UNAVAILABLE, null) }
                    catch (e: Exception) { DiagnosticExportResult(ExportStatus.IO_ERROR, null,
                        issues = listOf(DiagnosticIssue(null, exportFailure(e)))) }
                    catch (_: OutOfMemoryError) { DiagnosticExportResult(ExportStatus.IO_ERROR, null) }
                    finally { busy.set(false) }
                callback.onComplete(result)
            }, "PebbleLog-diagnostic-export").start()
        } catch (_: OutOfMemoryError) { busy.set(false); return false }
          catch (_: SecurityException) { busy.set(false); return false }
        return true
    }

    private fun files(app: Context, cfg: DiagnosticExportConfig, issues: MutableList<DiagnosticIssue>): List<File> {
        val root = File(app.noBackupFilesDir, DiagnosticJournal.ROOT)
        if (root.canonicalFile != File(app.noBackupFilesDir.canonicalFile, root.name)) throw IOException("source_directory")
        if (!root.exists()) return emptyList()
        val result = mutableListOf<File>()
        for (dir in root.listFiles() ?: throw IOException("source_directory")) {
            if (!dir.name.startsWith("p-")) continue
            val entries = if (dir.canonicalFile == File(root.canonicalFile, dir.name)) dir.listFiles() else null
            if (entries == null) { issues.add(DiagnosticIssue(null, "directory_unreadable")); continue }
            for (file in entries) {
                if (!DiagnosticJournal.NAME.matches(file.name)) continue
                val time = file.name.substringAfter("d-").substringBefore('-').toLongOrNull() ?: continue
                if (time in cfg.fromTime..cfg.toTime) result.add(file)
            }
        }
        return result.sortedWith(compareByDescending<File> { it.name.substringAfter("d-").substringBefore('-').toLong() }
            .thenBy { it.name })
    }

    private fun export(app: Context, cfg: DiagnosticExportConfig): DiagnosticExportResult {
        if (cfg.fromTime > cfg.toTime || cfg.process?.isBlank() == true || (cfg.pid != null && cfg.pid <= 0) ||
            cfg.maxEvents !in 1..64 || cfg.maxContextRecords !in 0..128 || cfg.precedingMillis !in 0..600000L)
            return DiagnosticExportResult(ExportStatus.INVALID_REQUEST, null)
        val dest = File(app.cacheDir, "pebblelog-exports")
        if (dest.canonicalFile != File(app.cacheDir.canonicalFile, dest.name) || (!dest.isDirectory && !dest.mkdir()))
            throw IOException("cache_directory")
        val stem = "pb-diag-" + UUID.randomUUID()
        val temp = File(dest, stem + ".pending")
        val output = File(dest, stem + ".jsonl")
        if (!BudgetOutput.createExport(app, temp)) throw IOException("cache_create")
        try {
            val result = BudgetOutput.text(app, temp).use { writer ->
                writeRows(app, cfg) { line -> writer.write(line); writer.newLine() }
            }
            if (!temp.renameTo(output)) throw IOException("cache_publish")
            return result.copy(file = output)
        } finally { temp.delete() }
    }

    internal fun writeRows(app: Context, cfg: DiagnosticExportConfig, emit: (String) -> Unit): DiagnosticExportResult {
        val issues = mutableListOf<DiagnosticIssue>()
        val files = files(app, cfg, issues)
        var emitted = 0
        var omitted = 0
        var incomplete = false
        var previous: ContextRows? = null
        for (file in files) {
            val event = try { DiagnosticJournal.read(file) }
            catch (e: FrameKeyException) {
                issues.add(DiagnosticIssue(file.name, "key_" + e.failure.name.lowercase())); continue
            } catch (_: javax.crypto.BadPaddingException) {
                issues.add(DiagnosticIssue(file.name, "authentication_failed")); continue
            } catch (_: Exception) {
                issues.add(DiagnosticIssue(file.name, "unreadable_diagnostic")); continue
            }
            if ((cfg.process != null && cfg.process != event.getString("process")) ||
                (cfg.pid != null && cfg.pid != event.getInt("pid"))) continue
            if (emitted >= cfg.maxEvents) { omitted++; continue }
            if (!cfg.includeTraceData) event.remove("dataBase64")
            if (cfg.maxContextRecords > 0) {
                val window = Window(event.getString("process"), event.getInt("pid"), event.optLong("sessionStart",0), event.getLong("time"))
                val context = previous?.takeIf { it.window == window } ?: correlate(app, cfg, window)
                previous = context
                event.put("context", context.rows).put("contextFrom", context.from)
                    .put("contextOmitted", context.omitted).put("contextGaps", context.gaps)
                if (context.gaps.length() > 0 || context.omitted > 0) incomplete = true
            }
            emit(event.toString())
            emitted++
        }
        val status = if (incomplete || omitted > 0 || issues.isNotEmpty()) ExportStatus.PARTIAL else ExportStatus.COMPLETE
        return DiagnosticExportResult(status, null, emitted, omitted, issues.toList())
    }

    private data class Window(val process: String, val pid: Int, val sessionStart: Long, val time: Long)
    private class ContextRows(val window: Window, val from: Long, val rows: JSONArray, val omitted: Long, val gaps: JSONArray)

    private fun correlate(app: Context, cfg: DiagnosticExportConfig, window: Window): ContextRows {
        val from = maxOf(window.time - cfg.precedingMillis, window.sessionStart)
        val rows = PriorityQueue(cfg.maxContextRecords, order)
        var matches = 0L
        val source = ExportConfig(from, window.time, window.process)
        val coverage = Exporter.visitRows(Exporter.sourceRoot(app), source) { encoded ->
            val row = JSONObject(encoded)
            if (row.getInt("pid") == window.pid) {
                matches++
                val text = row.getString("message")
                if (text.length > 1024) {
                    row.put("message", text.take(if (text[1023].isHighSurrogate()) 1023 else 1024))
                    row.put("contextTruncated", true)
                }
                if (rows.size < cfg.maxContextRecords) rows.add(row)
                else if (order.compare(row, rows.peek()) > 0) { rows.poll(); rows.add(row) }
            }
        }
        val gaps = JSONArray()
        for (segment in coverage) if (segment.diagnostic != "complete") {
            gaps.put(JSONObject().put("fileId", segment.fileId).put("reason", segment.diagnostic)
                .put("verifiedBytes", segment.verifiedBytes).put("observedBytes", segment.observedBytes))
        }
        return ContextRows(window, from, JSONArray(rows.sortedWith(order)), matches - rows.size, gaps)
    }
}
