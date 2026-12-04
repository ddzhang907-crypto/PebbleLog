package dev.pebblelog

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import dev.pebblelog.internal.NativeBridge
import dev.pebblelog.internal.RecordVisitor
import dev.pebblelog.internal.StorageLease
import dev.pebblelog.internal.BudgetExceeded
import dev.pebblelog.internal.BudgetOutput
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

enum class ExportFormat { TEXT, JSONL, ENCRYPTED_ORIGINAL }
enum class ExportStatus { COMPLETE, PARTIAL, INVALID_REQUEST, IO_ERROR, NATIVE_UNAVAILABLE }

data class ExportConfig @JvmOverloads constructor(
    val fromTime: Long = Long.MIN_VALUE,
    val toTime: Long = Long.MAX_VALUE,
    val process: String? = null,
    val fileId: String? = null,
    val format: ExportFormat = ExportFormat.JSONL
)

data class SegmentCoverage(
    val process: String?, val fileId: String?, val diagnostic: String,
    val verifiedBytes: Long? = null, val observedBytes: Long? = null,
    val firstSequence: Long? = null, val lastSequence: Long? = null, val exportedRecords: Long = 0
)

data class ExportResult(val request: ExportConfig, val status: ExportStatus, val file: File?,
                        val segments: List<SegmentCoverage>)
fun interface ExportCallback { fun onComplete(result: ExportResult) }

internal fun exportFailure(e: Exception): String = when {
    e is BudgetExceeded -> e.limit.name.lowercase()
    e.message in setOf("cache_directory", "cache_create", "cache_publish", "source_directory") -> e.message!!
    else -> "export_io_failed"
}

internal object Exporter {
    private val running = AtomicBoolean()
    private val idPattern = Regex("[0-9a-f]{32}")
    private val segment = Regex("""(pb--?\d+-\d+-([0-9a-f]{32}))\.(active|partial\.pblog|pblog)""")

    fun start(context: Context, config: ExportConfig, callback: ExportCallback): Boolean {
        if (!running.compareAndSet(false, true)) return false
        try {
            Thread({
                val result = try {
                    StorageLease.export(context)?.use { export(context, config) }
                        ?: ExportResult(config, ExportStatus.IO_ERROR, null,
                            listOf(SegmentCoverage(config.process, config.fileId, "export_lock_failed")))
                }
                    catch (_: LinkageError) { ExportResult(config, ExportStatus.NATIVE_UNAVAILABLE, null, emptyList()) }
                    catch (e: Exception) { ExportResult(config, ExportStatus.IO_ERROR, null,
                        listOf(SegmentCoverage(config.process, config.fileId, exportFailure(e)))) }
                    catch (_: OutOfMemoryError) { ExportResult(config, ExportStatus.IO_ERROR, null, emptyList()) }
                    finally { running.set(false) }
                callback.onComplete(result)
            }, "PebbleLog-export").start()
        } catch (_: OutOfMemoryError) { running.set(false); return false }
          catch (_: SecurityException) { running.set(false); return false }
        return true
    }

    private class Snapshot : java.io.Closeable {
        var dir = ""
        var name = ""
        var length = -1L
        var file: ParcelFileDescriptor? = null
        var inventory: Array<String>? = null
        override fun close() { file?.close() }
    }

    private fun export(app: Context, cfg: ExportConfig): ExportResult {
        if (cfg.fromTime > cfg.toTime || cfg.process?.isBlank() == true ||
            (cfg.fileId != null && !idPattern.matches(cfg.fileId)) ||
            (cfg.format == ExportFormat.ENCRYPTED_ORIGINAL && (cfg.process == null || cfg.fileId == null ||
                cfg.fromTime != Long.MIN_VALUE || cfg.toTime != Long.MAX_VALUE)))
            return ExportResult(cfg, ExportStatus.INVALID_REQUEST, null, emptyList())
        val root = sourceRoot(app)
        val destination = File(app.cacheDir, "pebblelog-exports")
        if (destination.canonicalFile != File(app.cacheDir.canonicalFile, destination.name) ||
            (!destination.isDirectory && !destination.mkdir())) throw IOException("cache_directory")
        val stem = "pb-export-" + UUID.randomUUID()
        if (cfg.format == ExportFormat.ENCRYPTED_ORIGINAL) return copyOriginal(app, root, destination, stem, cfg)
        val partial = File(destination, "$stem.pending")
        val output = File(destination, stem + if (cfg.format == ExportFormat.JSONL) ".jsonl" else ".txt")
        if (!BudgetOutput.createExport(app, partial)) throw IOException("cache_create")
        val coverage: List<SegmentCoverage>
        try {
            coverage = BudgetOutput.text(app, partial).use { writer ->
                visitRows(root, cfg) { line -> writer.write(line); writer.write("\n") }
            }
            if (!partial.renameTo(output)) throw IOException("cache_publish")
        } finally { partial.delete() }
        val complete = coverage.all { it.diagnostic == "complete" }
        return ExportResult(cfg, if (complete) ExportStatus.COMPLETE else ExportStatus.PARTIAL, output, coverage.toList())
    }

    internal fun sourceRoot(app: Context): File {
        System.loadLibrary("pebblelog")
        val root = File(app.noBackupFilesDir, "pebblelog")
        if (root.canonicalFile != File(app.noBackupFilesDir.canonicalFile, root.name)) throw IOException("source_directory")
        return root
    }

    internal fun visitRows(root: File, cfg: ExportConfig, emit: (String) -> Unit): List<SegmentCoverage> =
        visitTimedRows(root, cfg) { line, _ -> emit(line) }

    internal fun visitTimedRows(root: File, cfg: ExportConfig, emit: (String, Long) -> Unit): List<SegmentCoverage> {
        val coverage = mutableListOf<SegmentCoverage>()
        Snapshot().use { own ->
            if (PebbleLog.getInitializationResult() == PebbleLog.InitResult.READY) {
                val barrier = PebbleLog.flush(true, 5000)
                if (barrier != PebbleLog.OperationResult.COMPLETED)
                    coverage.add(SegmentCoverage(null, null, "flush_" + barrier.name.lowercase()))
                val captured = NativeBridge.nativeSnapshot { dir, name, descriptor, bytes ->
                    own.dir = dir
                    own.name = name
                    own.length = bytes
                    own.file = ParcelFileDescriptor.fromFd(descriptor)
                    own.inventory = StorageLease.list(File(root, dir))
                    true
                }
                if (!captured) coverage.add(SegmentCoverage(null, null, "snapshot_unavailable"))
            }
            collect(root, cfg, own, coverage, emit)
        }
        return coverage
    }

    private fun copyOriginal(app: Context, root: File, dest: File, stem: String, cfg: ExportConfig): ExportResult {
        val process = requireNotNull(cfg.process)
        val id = requireNotNull(cfg.fileId)
        fun unavailable(reason: String) = ExportResult(cfg, ExportStatus.PARTIAL, null,
            listOf(SegmentCoverage(process, id, reason)))
        val dirs = root.list() ?: return unavailable(if (root.exists()) "directory_unreadable" else "process_missing")
        val name = dirs.singleOrNull { it.startsWith("p-") && Uri.decode(it.substring(2)) == process }
            ?: return unavailable("process_missing")
        val dir = File(root, name)
        if (dir.canonicalFile != File(root.canonicalFile, name)) return unavailable("directory_unreadable")
        val files = StorageLease.list(dir) ?: return unavailable("directory_unreadable")
        val candidates = files.mapNotNull(segment::matchEntire).filter { it.groupValues[2] == id }
        if (candidates.isEmpty()) return unavailable("file_missing")
        if (candidates.size != 1) return unavailable("ambiguous_file")
        val match = candidates.single()
        if (match.groupValues[3] == "active") return unavailable("not_sealed")
        val temp = File(dest, stem + ".pending")
        val output = File(dest, stem + ".pblog")
        if (!BudgetOutput.createExport(app, temp)) throw IOException("cache_create")
        try {
            val source = File(dir, match.value)
            val result = BudgetOutput.reserve(app, BudgetOutput.EXPORT, source.length()) {
                ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_WRITE_ONLY).use {
                    NativeBridge.nativeCopyEncrypted(source.absolutePath, match.groupValues[1], process, it.fd)
                }
            }
            if (result != "copied_encrypted") return unavailable(result)
            if (!temp.renameTo(output)) throw IOException("cache_publish")
            return ExportResult(cfg, ExportStatus.COMPLETE, output,
                listOf(SegmentCoverage(process, id, result, observedBytes = output.length())))
        } finally { temp.delete() }
    }

    private fun collect(root: File, cfg: ExportConfig, own: Snapshot, coverage: MutableList<SegmentCoverage>, emit: (String, Long) -> Unit) {
        val dirs = if (root.exists()) root.list() else emptyArray()
        if (dirs == null) {
            coverage.add(SegmentCoverage(cfg.process, cfg.fileId, "directory_unreadable"))
            return
        }
        val processDirs = (dirs.asList() + listOf(own.dir)).distinct().filter { it.startsWith("p-") }.sorted()
        var processFound = false
        var fileFound = false
        for (dir in processDirs) {
            val process = Uri.decode(dir.substring(2))
            if (cfg.process != null && cfg.process != process) continue
            processFound = true
            val folder = File(root, dir)
            val names = if (folder.canonicalFile != File(root.canonicalFile, dir)) null
                else if (dir == own.dir) own.inventory else StorageLease.list(folder)
            if (names == null) {
                coverage.add(SegmentCoverage(process, null, "directory_unreadable"))
                continue
            }
            for (name in names.sorted()) {
                val parts = segment.matchEntire(name) ?: continue
                val (stem, id, suffix) = parts.destructured
                if (cfg.fileId != null && cfg.fileId != id) continue
                fileFound = true
                val current = dir == own.dir && name == own.name
                if (suffix == "active" && !current) {
                    coverage.add(SegmentCoverage(process, id, "active_unknown_range"))
                    continue
                }
                val fd = if (current) own.file?.fd ?: -1 else -1
                coverage.add(decode(File(folder, name), fd, if (current) own.length else -1, stem, id,
                    process, suffix == "partial.pblog", cfg, emit))
            }
        }
        if (cfg.process != null && !processFound) coverage.add(SegmentCoverage(cfg.process, cfg.fileId, "process_missing"))
        else if (cfg.fileId != null && !fileFound) coverage.add(SegmentCoverage(cfg.process, cfg.fileId, "file_missing"))
    }

    private fun decode(file: File, fd: Int, limit: Long, stem: String, id: String, process: String,
                       partial: Boolean, cfg: ExportConfig, emit: (String, Long) -> Unit): SegmentCoverage {
        var first: Long? = null
        var last: Long? = null
        var exported = 0L
        val range = longArrayOf(-1, -1)
        val visit = RecordVisitor { sequence, wall, elapsed, pid, tid, level, source, flags, tag, message ->
            if (first == null) first = sequence
            last = sequence
            if (wall in cfg.fromTime..cfg.toTime) {
                val t = JSONObject.quote(String(tag, Charsets.UTF_8))
                val m = JSONObject.quote(String(message, Charsets.UTF_8))
                val p = JSONObject.quote(process)
                val line = if (cfg.format == ExportFormat.JSONL)
                    """{"process":$p,"fileId":"$id","sequence":$sequence,"wallMillis":$wall,"elapsedNanos":$elapsed,"pid":$pid,"tid":$tid,"level":$level,"source":$source,"flags":$flags,"tag":$t,"message":$m}"""
                else "$wall $p $pid/$tid #$sequence level=$level source=$source flags=$flags $t $m"
                emit(line, wall)
                exported++
            }
            true
        }
        val result = NativeBridge.nativeInspect(file.absolutePath, fd, limit, stem, process, visit, range)
        val reason = if (partial && result == "complete") "partial_segment" else result
        return SegmentCoverage(process, id, reason, range[1].takeIf { it >= 0 }, range[0].takeIf { it >= 0 },
            first, last, exported)
    }
}
