package dev.pebblelog.sample;

import dev.pebblelog.Log;

final class JavaFacadeProbe {
    static int nullMessage(String tag) { return Log.d(tag, null); }

    static int[] calls(String tag) {
        Throwable tr = new IllegalStateException("synthetic-trace");
        return new int[]{
                Log.v(tag, "v"), Log.v(tag, "v", tr),
                Log.d(tag, "d"), Log.d(tag, "d", tr), Log.dLazy(tag, () -> "lazy"),
                Log.i(tag, "i"), Log.i(tag, "i", tr),
                Log.w(tag, "w"), Log.w(tag, tr), Log.w(tag, "w", tr),
                Log.e(tag, "e"), Log.e(tag, "e", tr),
                Log.wtf(tag, "wtf"), Log.wtf(tag, tr), Log.wtf(tag, "wtf", tr),
                Log.println(Log.INFO, tag, "println")
        };
    }
}
