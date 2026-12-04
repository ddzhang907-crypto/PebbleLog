package dev.pebblelog.sample

import androidx.test.platform.app.InstrumentationRegistry
import dev.pebblelog.Log
import dev.pebblelog.LogResult
import dev.pebblelog.PebbleLog
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ProductionIngressTest {
    @Test fun bothCallersReportActualAvailability() {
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
        assertEquals(PebbleLog.InitResult.ENGINE_NOT_READY, JavaInteropProbe.initialize(context))
        assertEquals(PebbleLog.InitResult.ENGINE_NOT_READY, PebbleLog.init(context, config))
        assertEquals(LogResult.UNAVAILABLE, JavaInteropProbe.write("tag", "Java"))
        assertEquals(LogResult.UNAVAILABLE, Log.d("tag", ""))
        assertEquals(LogResult.INVALID_ARGUMENT, Log.d("", "after init"))
    }
}
