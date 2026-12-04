package dev.pebblelog.sample

import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.pebblelog.Log
import dev.pebblelog.LogResult
import dev.pebblelog.PebbleLog
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProductionIngressTest {
    private fun waitReady() {
        val deadline = SystemClock.elapsedRealtime() + 5000
        while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY &&
            SystemClock.elapsedRealtime() < deadline) Thread.sleep(5)
        assertEquals(PebbleLog.InitResult.READY, PebbleLog.getInitializationResult())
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
        assertEquals(LogResult.INVALID_ARGUMENT, Log.d("", ""))
        assertEquals(LogResult.NOT_READY, Log.d("tag", ""))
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
        assertEquals(LogResult.ACCEPTED, Log.d("Kotlin", ""))
        assertEquals(LogResult.ACCEPTED, Log.d("大帧", large))
        assertEquals(LogResult.INVALID_ARGUMENT, Log.d("", "after init"))
        assertEquals(LogResult.INVALID_ARGUMENT, Log.d("T".repeat(65536), "oversize tag"))
        assertEquals(PebbleLog.OperationResult.COMPLETED, PebbleLog.flush(true, 5000))
        assertEquals(PebbleLog.OperationResult.COMPLETED, PebbleLog.close())
        val statistics = PebbleLog.getStatistics()!!
        assertTrue(statistics.closing && !statistics.writerFailed)
        assertEquals(listOf(3L, 3L, 3L, 3L), listOf(statistics.lastAccepted, statistics.lastWritten,
            statistics.lastCommitted, statistics.lastSynced))
        assertEquals(LogResult.CLOSED, Log.d("after", "close"))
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
        assertEquals(LogResult.ACCEPTED, Log.d("reopened", "new session"))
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
        assertEquals(LogResult.ACCEPTED, Log.d("rotate-kotlin", frame))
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
