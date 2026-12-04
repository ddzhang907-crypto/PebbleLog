package dev.pebblelog.benchmark;

import android.app.Activity;
import android.app.Instrumentation;
import dev.pebblelog.Log;
import dev.pebblelog.PebbleLog;

public final class BenchRunner extends Instrumentation {
    @Override public void onStart() {
        PebbleLog.init(getTargetContext(), new PebbleLog.Config.Builder().build());
        Log.i("Size", "synthetic");
        finish(Activity.RESULT_OK, null);
    }
}
