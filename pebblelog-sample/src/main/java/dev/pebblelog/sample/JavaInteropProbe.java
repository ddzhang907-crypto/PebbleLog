package dev.pebblelog.sample;

import android.content.Context;

import dev.pebblelog.Log;
import dev.pebblelog.LogAdmission;
import dev.pebblelog.PebbleLog;
import dev.pebblelog.internal.NativeSmoke;

final class JavaInteropProbe {
    private JavaInteropProbe() {}

    static long subtract(int left, int right) {
        return NativeSmoke.subtract(left, right);
    }

    static PebbleLog.InitResult initialize(Context context) {
        return PebbleLog.init(context, new PebbleLog.Config.Builder().build());
    }

    static int writeInfo(String tag, String message) {
        return Log.i(tag, message);
    }

    static int write(String tag, String message) {
        return LogAdmission.d(tag, message);
    }
}
