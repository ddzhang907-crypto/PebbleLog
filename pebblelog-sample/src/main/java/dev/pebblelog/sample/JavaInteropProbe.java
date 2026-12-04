package dev.pebblelog.sample;

import dev.pebblelog.internal.NativeSmoke;

final class JavaInteropProbe {
    private JavaInteropProbe() {}

    static long subtract(int left, int right) {
        return NativeSmoke.subtract(left, right);
    }
}
