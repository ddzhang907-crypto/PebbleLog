package dev.pebblelog.soak;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Debug;
import android.os.Process;
import android.os.SystemClock;
import dev.pebblelog.*;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

public final class SoakRunner extends Instrumentation {
    private Bundle args;
    @Override public void onCreate(Bundle input) { super.onCreate(input); args = input; start(); }
    private static void require(boolean value, String message) {
        if (!value) throw new IllegalStateException(message);
    }
    private static long q(long[] sorted, int size, int percent) {
        return sorted[(int)(((long) size * percent + 99) / 100 - 1)];
    }
    private static int fdCount() {
        String[] fds = new File("/proc/self/fd").list();
        if (fds == null) throw new IllegalStateException("fd_count");
        return fds.length;
    }

    private JSONObject write(Context app, String token, SharedPreferences state, int seconds, long initNs) throws Exception {
        require(seconds >= 10 && seconds <= 1800, "window");
        char[] padding = new char[200];
        Arrays.fill(padding, 's');
        String suffix = "/" + new String(padding);
        int calls = 0, accepted = 0, full = 0, peakFds = fdCount();
        long heapStart = Debug.getNativeHeapAllocatedSize(), heapPeak = heapStart, diskPeak = 0;
        long begin = SystemClock.elapsedRealtime(), nextSample = begin, cpu = Process.getElapsedCpuTime();
        long[] durations = new long[seconds * 24 + 100];
        PebbleLog.Statistics prior = PebbleLog.getStatistics();
        long base = prior == null ? 0 : prior.getLastAccepted();
        long priorFull = prior == null ? 0 : prior.queueFull(Log.INFO);
        long from = System.currentTimeMillis();
        while (SystemClock.elapsedRealtime() - begin < seconds * 1000L) {
            String body = token + "/" + accepted + suffix;
            long start = System.nanoTime();
            int code = LogAdmission.i("SyntheticSoak", body);
            durations[calls++] = System.nanoTime() - start;
            if (code == LogResult.ACCEPTED) accepted++;
            else if (code == LogResult.QUEUE_FULL) full++;
            else throw new IllegalStateException("admission=" + code);
            if (SystemClock.elapsedRealtime() >= nextSample) {
                StorageUsage usage = PebbleLog.getStorageUsage(app);
                require(usage != null && usage.getTotalBytes() <= usage.getBudget().getTotalBytes(), "disk_limit");
                diskPeak = Math.max(diskPeak, usage.getTotalBytes());
                heapPeak = Math.max(heapPeak, Debug.getNativeHeapAllocatedSize());
                peakFds = Math.max(peakFds, fdCount());
                nextSample += 5000;
            }
            SystemClock.sleep(50);
        }
        long elapsed = SystemClock.elapsedRealtime() - begin, to = System.currentTimeMillis();
        require(PebbleLog.flush(true, 20000) == PebbleLog.OperationResult.COMPLETED, "sync");
        PebbleLog.Statistics stats = PebbleLog.getStatistics();
        require(stats != null && stats.getLastAccepted() == base + accepted && stats.getLastSynced() == base + accepted &&
                stats.queueFull(Log.INFO) == priorFull + full && accepted > 0, "watermarks");
        require(state.edit().putString("token", token).putLong("from", from).putLong("to", to)
                .putInt("count", accepted).putLong("base",base).putInt("pid", Process.myPid()).commit(), "checkpoint");
        Arrays.sort(durations, 0, calls);
        // Leave the synced active segment for the next process to recover.
        return new JSONObject().put("calls", calls).put("accepted", accepted).put("full", full).put("activeMillis", elapsed)
                .put("initNs", initNs).put("p50ns", q(durations,calls,50)).put("p95ns", q(durations,calls,95))
                .put("p99ns", q(durations,calls,99)).put("nativeStart", heapStart).put("nativePeak", heapPeak)
                .put("nativeEnd", Debug.getNativeHeapAllocatedSize()).put("peakFds", peakFds)
                .put("diskPeak", diskPeak).put("cpuMillis", Process.getElapsedCpuTime()-cpu);
    }

    private JSONObject readback(Context app, String token, SharedPreferences state, boolean fresh) throws Exception {
        require(token.equals(state.getString("token","")) && (state.getInt("pid",-1) != Process.myPid()) == fresh, "process_identity");
        long deadline = SystemClock.elapsedRealtime() + 20000;
        while (SystemClock.elapsedRealtime() < deadline) {
            PebbleLog.Statistics s = PebbleLog.getStatistics();
            if (PebbleLog.getInitializationResult() == PebbleLog.InitResult.READY && s != null && s.getRecoveryFinished()) break;
            SystemClock.sleep(10);
        }
        require(PebbleLog.getStatistics().getRecoveryFinished(), "recovery_timeout");
        if (fresh) require(PebbleLog.close(20000) == PebbleLog.OperationResult.COMPLETED, "close");
        ArrayBlockingQueue<ExportResult> callback = new ArrayBlockingQueue<>(1);
        ExportConfig scope = new ExportConfig(state.getLong("from",0), state.getLong("to",0), app.getPackageName());
        require(PebbleLog.exportLogs(app,scope,callback::add), "export_start");
        ExportResult result = callback.poll(120, TimeUnit.SECONDS);
        require(result != null && result.getFile() != null, "export");
        int count = 0;
        long fullBytes = result.getFile().length();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(result.getFile()), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                JSONObject record = new JSONObject(line);
                require(record.getInt("pid") == state.getInt("pid",-1) &&
                        record.getString("message").startsWith(token + "/" + count + "/") &&
                        record.getLong("sequence") == state.getLong("base",0L)+count+1L, "recovered_sequence");
                count++;
            }
        } finally { require(result.getFile().delete(), "cache_cleanup"); }
        require(count == state.getInt("count",-1), "recovered_count");
        int partial = 0;
        for (SegmentCoverage seg : result.getSegments()) {
            if (!"complete".equals(seg.getDiagnostic())) {
                require("partial_segment".equals(seg.getDiagnostic()), "coverage=" + seg.getDiagnostic());
                partial++;
            }
        }
        return new JSONObject().put("decoded",count).put("exportBytes",fullBytes).put("partialSegments",partial)
                .put("coverage",result.getStatus().name()).put("pid",Process.myPid());
    }

    @Override public void onStart() {
        Bundle out = new Bundle();
        try {
            Context app = getTargetContext();
            String token = args.getString("token"), phase = args.getString("phase");
            require(token != null && token.matches("[a-f0-9]{12}-[0-9]+"), "run_id");
            boolean encrypted = "encrypted".equals(args.getString("profile"));
            SharedPreferences state = app.getSharedPreferences("soak", Context.MODE_PRIVATE);
            long start = System.nanoTime();
            require(PebbleLog.init(app,new PebbleLog.Config.Builder().setEncryptionEnabled(encrypted).build())
                    == PebbleLog.InitResult.ENGINE_NOT_READY, "init");
            long initNs = System.nanoTime() - start;
            JSONObject metrics;
            if ("continuous".equals(phase)) {
                int target = Integer.parseInt(args.getString("seconds")), window = Integer.parseInt(args.getString("window"));
                int active = 0, index = 0;
                while (active < target) {
                    int seconds = Math.min(window, target-active);
                    String marker = token.substring(0,12) + "/" + index;
                    JSONObject written = write(app,marker,state,seconds,initNs);
                    JSONObject read = readback(app,marker,state,false);
                    active += seconds;
                    Bundle checkpoint = new Bundle();
                    checkpoint.putString("checkpoint",new JSONObject().put("write",written).put("read",read)
                            .put("activeSeconds",active).put("window",index++).toString());
                    sendStatus(1,checkpoint);
                }
                metrics = new JSONObject().put("activeSeconds",active).put("windows",index);
            } else if ("write".equals(phase)) {
                metrics = write(app,token,state,Integer.parseInt(args.getString("seconds")),initNs);
            } else {
                metrics = readback(app,"continuous-recovery".equals(phase) ? state.getString("token","") : token,state,true);
            }
            out.putString("measurement",metrics.toString());
            finish(Activity.RESULT_OK,out);
        } catch (Throwable failure) {
            out.putString("failure",android.util.Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED,out);
        }
    }
}
