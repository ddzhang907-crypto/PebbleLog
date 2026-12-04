package dev.pebblelog.sample

import android.net.Uri
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.pebblelog.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*

internal class ExportFixture {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    private fun export(config: ExportConfig): ExportResult {
        val done = CountDownLatch(1)
        var result: ExportResult? = null
        var offMain = false
        instrumentation.runOnMainSync {
            assertTrue(PebbleLog.exportLogs(app, config) {
                offMain = Looper.myLooper() != Looper.getMainLooper()
                result = it
                done.countDown()
            })
        }
        assertTrue(done.await(20, TimeUnit.SECONDS))
        assertTrue(offMain)
        return requireNotNull(result)
    }

    fun exportsFixedRangesDuringTwoProcessWrites() {
        val marker = "export-" + SystemClock.elapsedRealtimeNanos()
        val config = PebbleLog.Config.Builder().setLogcatEnabled(false).build()
        PebbleLog.init(app, config)
        val deadline = SystemClock.elapsedRealtime() + 5000
        while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY &&
            SystemClock.elapsedRealtime() < deadline) Thread.sleep(5)
        val uri = Uri.parse("content://dev.pebblelog.sample.exportfixture")
        val remote = app.contentResolver.call(uri, "start", marker, null)!!
        assertNotEquals(Process.myPid(), remote.getInt("pid"))
        val outputs = mutableListOf<File>()
        var damaged: File? = null
        val exportDir = File(app.cacheDir, "pebblelog-exports").apply { mkdirs() }
        val expired = File(exportDir, "pb-export-" + java.util.UUID.randomUUID() + ".txt").apply { writeText("synthetic"); setLastModified(1) }
        val unrelated = File(exportDir, "host-" + marker).apply { writeText("owned-by-test"); setLastModified(1) }
        try {
            val since = System.currentTimeMillis()
            assertEquals(LogResult.ACCEPTED, Log.i("current", marker + "\u0000\n"))
            val full = export(ExportConfig(fromTime = since - 5000))
            val file = requireNotNull(full.file).also { outputs.add(it) }
            assertEquals(ExportStatus.PARTIAL, full.status)
            assertFalse(expired.exists())
            assertTrue(unrelated.isFile)
            val rows = file.useLines { lines -> lines.map(::JSONObject).filter { it.getString("message").startsWith(marker) }.toList() }
            assertEquals(setOf("current", "foreign-sealed"), rows.map { it.getString("tag") }.toSet())
            val mine = rows.single { it.getString("tag") == "current" }
            assertEquals(marker + "\u0000\n", mine.getString("message"))
            val other = rows.single { it.getString("tag") == "foreign-sealed" }
            val foreign = other.getString("process")
            assertTrue(full.segments.any { it.process == foreign && it.diagnostic == "active_unknown_range" && it.verifiedBytes == null })
            assertEquals(LogResult.ACCEPTED, Log.i("after", marker))
            val past = export(ExportConfig(0, since - 1, app.packageName, mine.getString("fileId")))
            val pastFile = requireNotNull(past.file).also { outputs.add(it) }
            assertEquals(ExportStatus.COMPLETE, past.status)
            assertEquals("", pastFile.readText())
            val id = other.getString("fileId")
            val seal = File(app.noBackupFilesDir, "pebblelog").walkTopDown().single { it.name.endsWith("-$id.pblog") }
            val original = seal.readBytes()
            val text = export(ExportConfig(process = foreign, fileId = id, format = ExportFormat.TEXT))
            assertEquals(ExportStatus.COMPLETE, text.status)
            assertTrue(requireNotNull(text.file).also { outputs.add(it) }.readText().contains(marker))
            assertArrayEquals(original, seal.readBytes())
            assertEquals(original.size.toLong(), text.segments.single().verifiedBytes)
            damaged = File(seal.parentFile, seal.name.removeSuffix(".pblog") + ".partial.pblog")
            damaged.writeBytes(original + byteArrayOf(80, 70, 82))
            val bad = export(ExportConfig(process = foreign, fileId = id))
            requireNotNull(bad.file).also { outputs.add(it) }
            assertEquals(ExportStatus.PARTIAL, bad.status)
            val gap = bad.segments.single { it.diagnostic == "truncated" }
            assertEquals(original.size.toLong(), gap.verifiedBytes)
            assertEquals(original.size + 3L, gap.observedBytes)
            assertTrue(damaged.delete())
            StorageReadProbe.verifyVanished(damaged, seal.name.removeSuffix(".pblog"), foreign)
            val missing = export(ExportConfig(fileId = "0".repeat(32)))
            requireNotNull(missing.file).also { outputs.add(it) }
            assertEquals("file_missing", missing.segments.single().diagnostic)
            assertEquals(ExportStatus.INVALID_REQUEST, export(ExportConfig(100, 1)).status)
        } finally {
            damaged?.delete()
            outputs.forEach { it.delete() }
            unrelated.delete()
            app.contentResolver.call(uri, "stop", null, null)
            PebbleLog.close()
        }
    }
}
