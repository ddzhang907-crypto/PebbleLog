package dev.pebblelog.sample

import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.pebblelog.Log
import dev.pebblelog.LogAdmission
import dev.pebblelog.LogResult
import dev.pebblelog.PebbleLog
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)
class ProductionIngressTest {
    @Test fun exportPreservesHistoryUnderQuota() = ExportFixture().preservesHistoryUnderQuota()
    @Test fun readOnlyExportDuringConcurrentWrites() = ExportFixture().exportsFixedRangesDuringTwoProcessWrites()

    private fun waitReady() {
        val deadline = SystemClock.elapsedRealtime() + 5000
        while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY &&
            SystemClock.elapsedRealtime() < deadline) Thread.sleep(5)
        assertEquals(PebbleLog.InitResult.READY, PebbleLog.getInitializationResult())
    }

    @Test fun facadeRulesMirrorAndFallback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val base = "PB" + SystemClock.elapsedRealtimeNanos().toString(16)
        val exact = base + "X"
        val cfg = PebbleLog.Config.Builder().setMinLevel(Log.WARN).setLogcatEnabled(false)
            .setTagPrefixLevel(base, Log.INFO).setTagPrefixLevel(base + "S", Log.DEBUG)
            .setTagLevel(exact, Log.VERBOSE).setTagLevel(base + "off", 8).build()
        assertEquals(PebbleLog.InitResult.ENGINE_NOT_READY, PebbleLog.init(context, cfg))
        waitReady()
        val dir = context.noBackupFilesDir.resolve("pebblelog")
        val prior = dir.walkTopDown().filter { it.extension == "pblog" }.toSet()
        assertTrue(Log.isLoggable(exact, Log.VERBOSE))
        assertTrue(!Log.isLoggable(base + "off", Log.ASSERT) && !Log.isLoggable(base, Log.DEBUG))
        var calls = 0
        assertEquals(0, Log.dLazy(base) { calls++; "unused" })
        assertEquals(1, Log.dLazy(base + "S") { calls++; "constructed" })
        assertEquals(1, calls)
        assertEquals(LogResult.INVALID_ARGUMENT, LogAdmission.println(1, base, "invalid"))
        assertTrue(Log.getStackTraceString(null).isEmpty())
        assertTrue(JavaFacadeProbe.calls(exact).all { it > 0 })
        assertTrue(JavaFacadeProbe.nullMessage(exact) < 0)
        assertEquals(0, Log.d(base, "filtered"))
        assertEquals("", Log.getStackTraceString(java.net.UnknownHostException("fixture")))
        val privateMarker = "private-masked-$base"
        assertEquals(LogResult.ACCEPTED, LogAdmission.i(base, privateMarker))
        assertEquals(PebbleLog.OperationResult.COMPLETED, PebbleLog.close())
        val rows = dir.walkTopDown().filter { it.extension == "pblog" && it !in prior && !it.name.endsWith(".partial.pblog") }
            .flatMap { StorageReadProbe.read(it).asSequence() }.filter { String(it.tag, Charsets.UTF_8).startsWith(base) }.toList()
        assertEquals(18, rows.size)
        assertEquals((2..7).toSet(), rows.map { it.priority }.toSet())
        assertTrue(rows.any { String(it.message, Charsets.UTF_8).contains("IllegalStateException: synthetic-trace") })
        assertTrue(rows.any { String(it.message, Charsets.UTF_8) == privateMarker })
        fun logcat(): String {
            val child = ProcessBuilder("logcat","-d","-v","raw","-s","$base:I","*:S").redirectErrorStream(true).start()
            val text = child.inputStream.bufferedReader().use { it.readText() }
            assertEquals(0, child.waitFor())
            return text
        }
        assertTrue(!logcat().contains(privateMarker))
        val only = PebbleLog.Config.Builder().setStorageEnabled(false).setMinLevel(Log.INFO).build()
        assertEquals(PebbleLog.InitResult.LOGCAT_ONLY, PebbleLog.init(context, only))
        assertEquals(LogResult.LOGCAT_ONLY, LogAdmission.i(base, "mirror-masked-$base"))
        assertTrue(Log.i(base, "ordinary-mirror") > 0)
        assertTrue(logcat().contains("mirror-masked-$base"))
        assertEquals(PebbleLog.OperationResult.COMPLETED, PebbleLog.close())
        val disabled = PebbleLog.Config.Builder().setStorageEnabled(false).setLogcatEnabled(false).build()
        assertEquals(PebbleLog.InitResult.DISABLED, PebbleLog.init(context, disabled))
        assertEquals(LogResult.UNAVAILABLE, LogAdmission.i(base, "disabled"))
        assertEquals(PebbleLog.OperationResult.COMPLETED, PebbleLog.close())

        val unusable = java.io.File.createTempFile("pebblelog-test-", ".file", context.cacheDir)
        try {
            val fault = object : android.content.ContextWrapper(context) {
                override fun getApplicationContext(): android.content.Context = this
                override fun getNoBackupFilesDir(): java.io.File = unusable
            }
            assertEquals(PebbleLog.InitResult.ENGINE_NOT_READY, PebbleLog.init(fault, PebbleLog.Config.Builder().build()))
            val stop = SystemClock.elapsedRealtime() + 5000
            while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY && SystemClock.elapsedRealtime() < stop)
                Thread.sleep(5)
            assertEquals(PebbleLog.InitResult.STORAGE_FAILED, PebbleLog.getInitializationResult())
            assertEquals(LogResult.LOGCAT_ONLY, LogAdmission.i(base, "fallback-masked-$base"))
            assertTrue(logcat().contains("fallback-masked-$base"))
            assertEquals(PebbleLog.OperationResult.COMPLETED, PebbleLog.close())
        } finally { unusable.delete() }
    }

    @Test fun bothCallersPersistAndReopenExactRecords() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = PebbleLog.Config.Builder().build()
        assertArrayEquals(intArrayOf(0, 1, 2, -1, -2, -3, -4, -5), intArrayOf(
            LogResult.ACCEPTED, LogResult.FILTERED, LogResult.LOGCAT_ONLY, LogResult.NOT_READY,
            LogResult.QUEUE_FULL, LogResult.INVALID_ARGUMENT, LogResult.CLOSED, LogResult.UNAVAILABLE
        ))
        assertEquals(PebbleLog.InitResult.INVALID_ARGUMENT, PebbleLog.init(null, config))
        assertEquals(PebbleLog.InitResult.INVALID_ARGUMENT, PebbleLog.init(context, null))
        assertEquals(LogResult.INVALID_ARGUMENT, JavaInteropProbe.write(null, "x"))
        assertEquals(LogResult.INVALID_ARGUMENT, JavaInteropProbe.write("x", null))
        assertEquals(LogResult.INVALID_ARGUMENT, LogAdmission.d("", ""))
        assertEquals(LogResult.NOT_READY, LogAdmission.d("tag", ""))
        val store = context.noBackupFilesDir.resolve("pebblelog")
        fun sealed() = store.walkTopDown().filter { it.extension == "pblog" }.toSet()
        assertEquals(PebbleLog.InitResult.ENGINE_NOT_READY, JavaInteropProbe.initialize(context))
        waitReady()
        val limit = SystemClock.elapsedRealtime() + 5000
        while (PebbleLog.getStatistics()?.recoveryFinished != true && SystemClock.elapsedRealtime() < limit)
            Thread.sleep(5)
        assertTrue(PebbleLog.getStatistics()!!.recoveryFinished)
        val existing = sealed()
        assertEquals(PebbleLog.InitResult.READY, PebbleLog.init(context, config))
        val start = System.currentTimeMillis()
        val large = "x".repeat(130 * 1024) + "🪨"
        assertEquals(LogResult.ACCEPTED, JavaInteropProbe.write("Java", "first\u0000row"))
        assertEquals(LogResult.ACCEPTED, LogAdmission.d("Kotlin", ""))
        assertEquals(LogResult.ACCEPTED, LogAdmission.d("大帧", large))
        assertEquals(LogResult.INVALID_ARGUMENT, LogAdmission.d("", "after init"))
        assertEquals(LogResult.INVALID_ARGUMENT, LogAdmission.d("T".repeat(65536), "oversize tag"))
        assertEquals(PebbleLog.OperationResult.COMPLETED, PebbleLog.flush(true, 5000))
        assertEquals(PebbleLog.OperationResult.COMPLETED, PebbleLog.close())
        val statistics = PebbleLog.getStatistics()!!
        assertTrue(statistics.closing && !statistics.writerFailed)
        assertEquals(listOf(3L, 3L, 3L, 3L), listOf(statistics.lastAccepted, statistics.lastWritten,
            statistics.lastCommitted, statistics.lastSynced))
        assertEquals(LogResult.CLOSED, LogAdmission.d("after", "close"))
        val firstFile = (sealed() - existing).single()
        val rows = StorageReadProbe.read(firstFile)
        assertEquals(listOf(1L, 2L, 3L), rows.map { it.sequence })
        assertEquals(listOf("Java", "Kotlin", "大帧"), rows.map { String(it.tag, Charsets.UTF_8) })
        assertEquals(listOf("first\u0000row", "", large), rows.map { String(it.message, Charsets.UTF_8) })
        rows.forEach {
            assertEquals(Process.myPid(), it.pid)
            assertEquals(Process.myTid(), it.tid)
            assertEquals(Log.DEBUG, it.priority)
            assertEquals(1, it.source)
            assertEquals(0, it.flags)
            assertTrue(it.wall in start..System.currentTimeMillis())
            assertTrue(it.mono > 0)
        }
        assertTrue(rows.zipWithNext().all { (a,b) -> a.mono <= b.mono })
        assertEquals(PebbleLog.InitResult.ENGINE_NOT_READY, PebbleLog.init(context, config))
        waitReady()
        assertEquals(LogResult.ACCEPTED, LogAdmission.d("reopened", "new session"))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertEquals(PebbleLog.OperationResult.BUSY, PebbleLog.flush(true, 5000))
            assertTrue(PebbleLog.close() in setOf(PebbleLog.OperationResult.TIMEOUT, PebbleLog.OperationResult.COMPLETED))
        }
        val closeLimit = SystemClock.elapsedRealtime() + 5000
        while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.CLOSING &&
            SystemClock.elapsedRealtime() < closeLimit) Thread.sleep(5)
        assertEquals(PebbleLog.InitResult.CLOSED, PebbleLog.getInitializationResult())
        val secondFile = (sealed() - existing - firstFile).single()
        assertEquals(1L, StorageReadProbe.read(secondFile).single().sequence)
        assertEquals(3, StorageReadProbe.read(firstFile).size)

        val rotate = PebbleLog.Config.Builder().setMaxFileSize(350 * 1024).setRetentionDays(7).build()
        assertEquals(PebbleLog.InitResult.INVALID_ARGUMENT,
            PebbleLog.init(context, PebbleLog.Config.Builder().setMaxFileSize(1024).build()))
        val priorSegments = sealed()
        assertEquals(PebbleLog.InitResult.ENGINE_NOT_READY, PebbleLog.init(context, rotate))
        waitReady()
        assertEquals(PebbleLog.InitResult.CONFIG_CONFLICT, JavaInteropProbe.initialize(context))
        val frame = "z".repeat(200 * 1024)
        assertEquals(LogResult.ACCEPTED, JavaInteropProbe.write("rotate-java", frame))
        assertEquals(LogResult.ACCEPTED, LogAdmission.d("rotate-kotlin", frame))
        assertEquals(PebbleLog.OperationResult.COMPLETED, PebbleLog.flush(true, 5000))
        assertEquals(PebbleLog.OperationResult.COMPLETED, PebbleLog.close())
        val rotated = sealed() - priorSegments
        assertEquals(2, rotated.size)
        val frames = rotated.flatMap { StorageReadProbe.read(it) }.sortedBy { it.sequence }
        assertEquals(listOf(1L, 2L), frames.map { it.sequence })
        assertEquals(listOf("rotate-java", "rotate-kotlin"), frames.map { String(it.tag, Charsets.UTF_8) })
        frames.forEach { assertEquals(frame, String(it.message, Charsets.UTF_8)) }
        assertEquals(0L, PebbleLog.getStatistics()!!.cleanupErrors)
    }
}
