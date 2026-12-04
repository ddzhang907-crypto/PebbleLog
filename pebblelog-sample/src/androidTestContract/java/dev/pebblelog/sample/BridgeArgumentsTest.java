package dev.pebblelog.sample;

import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

import dev.pebblelog.Log;
import dev.pebblelog.LogResult;
import dev.pebblelog.PebbleLog;
import dev.pebblelog.contract.ContractCapture;
import dev.pebblelog.internal.NativeBridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class BridgeArgumentsTest {
    @Test public void rejectsMalformedJniInputsWithoutChangingTheActiveReceiver() {
        assertEquals(PebbleLog.InitResult.ENGINE_NOT_READY,
                JavaInteropProbe.initialize(InstrumentationRegistry.getInstrumentation().getTargetContext()));
        assertEquals(NativeBridge.INIT_INVALID_ARGUMENT, NativeBridge.nativeInit(null));
        assertEquals(NativeBridge.INIT_INVALID_ARGUMENT, NativeBridge.nativeInit(new byte[3]));
        assertEquals(NativeBridge.INIT_INVALID_ARGUMENT, NativeBridge.nativeInit(new byte[]{1, 0, 0, 0}));
        assertEquals(LogResult.INVALID_ARGUMENT, NativeBridge.nativeWrite(0, "tag", "msg", NativeBridge.SOURCE_JAVA));
        assertEquals(LogResult.INVALID_ARGUMENT, NativeBridge.nativeWrite(Log.DEBUG, "tag", "msg", -1));
        assertEquals(LogResult.INVALID_ARGUMENT, NativeBridge.nativeWrite(Log.DEBUG, null, "msg", NativeBridge.SOURCE_JAVA));
        assertNull(ContractCapture.take());
        assertEquals(LogResult.ACCEPTED, Log.d("tag", "still reachable"));
        assertNotNull(ContractCapture.take());
    }
}
