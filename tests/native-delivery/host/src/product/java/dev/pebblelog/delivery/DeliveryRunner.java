package dev.pebblelog.delivery;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.os.SystemClock;
import dev.pebblelog.Log;
import dev.pebblelog.LogResult;
import dev.pebblelog.PebbleLog;
import dev.pebblelog.internal.NativeBridge;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class DeliveryRunner extends Instrumentation {
    private static native int status();
    private static native int produce(String tag);

    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    private static void check(boolean ok, String detail) { if (!ok) throw new AssertionError(detail); }

    private Set<File> segments() {
        Set<File> result = new HashSet<>();
        File[] dirs = new File(getTargetContext().getNoBackupFilesDir(), "pebblelog").listFiles();
        if (dirs != null) for (File dir : dirs) {
            File[] files = dir.listFiles((d, name) -> name.endsWith(".pblog"));
            if (files != null) result.addAll(Arrays.asList(files));
        }
        return result;
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            System.loadLibrary("pebblelog");
            System.loadLibrary("hostprobe");
            result.putString("productAbi", dev.pebblelog.internal.NativeSmoke.buildInfo());
            check(status() == LogResult.NOT_READY, "C before init");
            String tag = "external-" + SystemClock.elapsedRealtimeNanos();
            PebbleLog.Config config = new PebbleLog.Config.Builder().setMinLevel(Log.DEBUG)
                    .setLogcatEnabled(false).setTagLevel("quiet", Log.ERROR).build();
            check(PebbleLog.init(getTargetContext(), config) == PebbleLog.InitResult.ENGINE_NOT_READY, "start");
            long until = SystemClock.elapsedRealtime() + 5000;
            while ((PebbleLog.getInitializationResult() != PebbleLog.InitResult.READY ||
                    !PebbleLog.getStatistics().getRecoveryFinished()) && SystemClock.elapsedRealtime() < until)
                SystemClock.sleep(5);
            check(PebbleLog.getInitializationResult() == PebbleLog.InitResult.READY, "storage");
            Set<File> before = segments();
            check(Log.i(tag, "java") == LogResult.ACCEPTED && KotlinConsumer.write(tag) == LogResult.ACCEPTED, "JVM calls");
            check(produce(tag) == LogResult.ACCEPTED, "C and C++ calls");
            check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED && status() == LogResult.CLOSED, "close");
            Set<File> files = segments();
            files.removeAll(before);
            check(files.size() == 1, "one shared segment");
            List<String> bodies = new ArrayList<>();
            String parsed = NativeBridge.nativeReadSegment(files.iterator().next().getAbsolutePath(),
                    (seq, wall, mono, pid, tid, level, source, flags, rawTag, body) -> {
                        bodies.add(new String(body, StandardCharsets.UTF_8));
                        check(seq == bodies.size() && flags == 0 && wall > 0 && mono > 0, "metadata");
                        check(source == (seq <= 2 ? 1 : 2) && level == (seq == 4 ? Log.WARN : Log.INFO), "source and level");
                        check(tag.equals(new String(rawTag, StandardCharsets.UTF_8)), "tag ownership");
                        return true;
                    });
            check("complete".equals(parsed) && bodies.size() == 4, "parser coverage");
            check(bodies.subList(0,3).equals(Arrays.asList("java","kotlin","c\0z")), "borrowed bytes");
            check(bodies.get(3).matches("\\[product\\.cpp:[0-9]+\\] cpp"), "opt-in basename and line");
            result.putString("delivery", "PASS");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            result.putString("failure", failure.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
