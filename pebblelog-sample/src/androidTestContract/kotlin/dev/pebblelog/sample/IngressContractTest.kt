package dev.pebblelog.sample

import androidx.test.platform.app.InstrumentationRegistry
import dev.pebblelog.Log
import dev.pebblelog.LogAdmission
import dev.pebblelog.LogResult
import dev.pebblelog.PebbleLog
import dev.pebblelog.contract.CapturedRecord
import dev.pebblelog.contract.ContractCapture
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class IngressContractTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun startCapture() {
        assertEquals(PebbleLog.InitResult.ENGINE_NOT_READY, JavaInteropProbe.initialize(context))
        while (ContractCapture.take() != null) { /* drain previous test records */ }
    }

    private fun take(): CapturedRecord = checkNotNull(ContractCapture.take()) { "Missing accepted record" }

    private fun <T> concurrent(calls: Int, action: (Int) -> T): List<T> {
        val workers = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        return try {
            val pending = (0 until calls).map { index ->
                workers.submit<T> {
                    start.await()
                    action(index)
                }
            }
            start.countDown()
            pending.map { it.get(10, TimeUnit.SECONDS) }
        } finally {
            workers.shutdownNow()
        }
    }

    @Test fun concurrentInitializationIsIdempotent() {
        val app = context
        val results = concurrent(24) { index ->
            if (index % 2 == 0) JavaInteropProbe.initialize(app)
            else PebbleLog.init(app, PebbleLog.Config.Builder().build())
        }
        assertEquals(setOf(PebbleLog.InitResult.ENGINE_NOT_READY), results.toSet())
        assertEquals(LogResult.ACCEPTED, LogAdmission.d("init", "reachable"))
        assertEquals("reachable", String(take().message, Charsets.UTF_8))
    }

    @Test fun javaAndKotlinDeliverExactBytesAndSource() {
        startCapture()
        assertEquals(LogResult.INVALID_ARGUMENT, JavaInteropProbe.write(null, "x"))
        assertEquals(LogResult.INVALID_ARGUMENT, JavaInteropProbe.write("tag", null))
        assertEquals(LogResult.INVALID_ARGUMENT, LogAdmission.d("", "invalid"))
        assertNull(ContractCapture.take())
        val tag = "标签\u0000尾"
        // The surrogate pair straddles the JNI conversion chunk boundary.
        val body = "a".repeat(255) + "🪨\u0000中文\n"
        assertEquals(LogResult.ACCEPTED, JavaInteropProbe.write(tag, body))
        assertEquals(LogResult.ACCEPTED, LogAdmission.d("Kotlin", ""))
        val first = take()
        val second = take()
        assertArrayEquals(tag.toByteArray(), first.tag)
        assertArrayEquals(body.toByteArray(), first.message)
        assertArrayEquals("Kotlin".toByteArray(), second.tag)
        assertArrayEquals(byteArrayOf(), second.message)
        for (record in listOf(first, second)) {
            assertEquals(Log.DEBUG, record.priority)
            assertEquals(1, record.source) // JAVA for either JVM language.
            assertEquals(0, record.flags)
        }
        assertEquals(first.sequence + 1, second.sequence)
        assertNull(ContractCapture.take())
    }

    @Test fun isolatedSurrogatesAreReplacedAndMarked() {
        startCapture()
        assertEquals(LogResult.ACCEPTED, LogAdmission.d("bad\udc00", "\ud800A\udfff\ud800"))
        val record = take()
        assertEquals(ContractCapture.REPLACED, record.flags)
        assertArrayEquals("bad\ufffd".toByteArray(), record.tag)
        assertArrayEquals("\ufffdA\ufffd\ufffd".toByteArray(), record.message)
    }

    @Test fun truncatesOnlyAtCompleteUtf8Boundaries() {
        startCapture()
        val limit = 256 * 1024
        val prefix = "a".repeat(limit - 4)
        val exact = prefix + "🪨"
        for ((input, expected) in listOf(exact to exact, exact + "x" to exact,
            prefix + "a🪨" to prefix + "a", "x".repeat(limit + 1) to "x".repeat(limit))) {
            assertEquals(LogResult.ACCEPTED, LogAdmission.d("limit", input))
            val record = take()
            assertArrayEquals(expected.toByteArray(), record.message)
            assertEquals(if (input == expected) 0 else ContractCapture.TRUNCATED, record.flags)
        }
    }

    @Test fun eachAcceptedConcurrentWriteCanBeTakenOnce() {
        startCapture()
        assertEquals(LogResult.ACCEPTED, LogAdmission.d("sequence", "before"))
        val base = take().sequence
        val outcomes = concurrent(40) { index ->
            val text = "message-$index"
            val code = if (index % 2 == 0) LogAdmission.d("threads", text)
                else JavaInteropProbe.write("threads", text)
            text to code
        }
        val accepted = outcomes.filter { it.second == LogResult.ACCEPTED }.map { it.first }
        assertEquals(8, accepted.size)
        assertEquals(32, outcomes.count { it.second == LogResult.QUEUE_FULL })
        val delivered = List(accepted.size) { take() }
        assertEquals(accepted.sorted(), delivered.map { String(it.message, Charsets.UTF_8) }.sorted())
        assertEquals((1..8).map { base + it }, delivered.map { it.sequence })
        assertNull(ContractCapture.take())
        assertEquals(LogResult.ACCEPTED, LogAdmission.d("sequence", "after"))
        assertEquals(base + 9, take().sequence)
    }

    @Test fun byteCapacityRejectsWithoutConsumingASequence() {
        startCapture()
        val large = "x".repeat(256 * 1024)
        repeat(3) { assertEquals(LogResult.ACCEPTED, LogAdmission.d("bytes", large)) }
        assertEquals(LogResult.QUEUE_FULL, LogAdmission.d("bytes", large))
        val initial = List(3) { take().sequence }
        assertTrue(initial.zipWithNext().all { (a, b) -> b == a + 1 })
        assertNull(ContractCapture.take())
        assertEquals(LogResult.ACCEPTED, LogAdmission.d("bytes", large))
        assertEquals(initial.last() + 1, take().sequence)
    }
}
