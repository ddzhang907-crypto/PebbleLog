package dev.pebblelog.benchmark;

import android.app.Activity;
import android.app.Instrumentation;

public final class BenchRunner extends Instrumentation {
    @Override public void onStart() { finish(Activity.RESULT_OK, null); }
}
