package dev.pebblelog.sample;

import android.os.Build;
import android.system.Os;
import android.system.OsConstants;

import org.junit.Test;

import java.util.Arrays;

import dev.pebblelog.internal.NativeSmoke;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class NativeSmokeTest {
    @Test
    public void registersForDeviceAbiAndReadsKernelPageSize() {
        String build = NativeSmoke.buildInfo();
        assertTrue(build, build.startsWith("C++17/"));
        String abi = build.substring("C++17/".length());
        assertTrue(build, Arrays.asList(Build.SUPPORTED_ABIS).contains(abi));
        long size = NativeSmoke.pageSize();
        assertTrue(size > 0);
        assertEquals(Os.sysconf(OsConstants._SC_PAGESIZE), size);
    }

    @Test
    public void javaPassesBothSignedArgumentsAndReceivesALong() {
        assertEquals(-5L, JavaInteropProbe.subtract(3, 8));
        assertEquals(4294967295L, JavaInteropProbe.subtract(Integer.MAX_VALUE, Integer.MIN_VALUE));
    }
}
