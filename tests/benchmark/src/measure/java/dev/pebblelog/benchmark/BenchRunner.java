package dev.pebblelog.benchmark;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.Debug;
import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import com.dianping.logan.Logan;
import com.dianping.logan.LoganConfig;
import com.tencent.mars.xlog.Xlog;
import dev.pebblelog.Log;
import dev.pebblelog.LogResult;
import dev.pebblelog.LogAdmission;
import dev.pebblelog.PebbleLog;
import dev.pebblelog.internal.NativeBridge;
import dev.pebblelog.internal.NativeSmoke;
import java.io.File;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

public final class BenchRunner extends Instrumentation {
    private static final String TAG = "PbPerf";
    private String backend, message;
    private int threads, seconds;
    private File files, cache;
    private final Set<File> before = new HashSet<>();

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        backend = args.getString("backend", "pebble");
        threads = Integer.parseInt(args.getString("threads", "1"));
        seconds = Integer.parseInt(args.getString("seconds", "0"));
        start();
    }

    private static void require(boolean value, String reason) {
        if (!value) throw new IllegalStateException(reason);
    }
    private Set<File> segments() {
        File store = new File(getTargetContext().getNoBackupFilesDir(), "pebblelog/p-dev.pebblelog.benchmark");
        File[] found = store.listFiles((dir, name) -> name.endsWith(".pblog"));
        return found == null ? new HashSet<>() : new HashSet<>(Arrays.asList(found));
    }
    private void prepare() {
        Context app = getTargetContext();
        char[] chars = new char[128];
        Arrays.fill(chars, 'x');
        message = new String(chars);
        File session = new File(app.getFilesDir(), "measurement-" + SystemClock.elapsedRealtimeNanos());
        files = new File(session, "logs");
        cache = new File(session, "cache");
        require(files.mkdirs() && cache.mkdir(), "fixture_directory");
        switch (backend) {
            case "pebble":
                PebbleLog.Config config = new PebbleLog.Config.Builder().setLogcatEnabled(false)
                        .setMaxStorageSize(256L * 1024 * 1024).build();
                require(PebbleLog.init(app, config) == PebbleLog.InitResult.ENGINE_NOT_READY, "init");
                long until = SystemClock.elapsedRealtime() + 10000;
                while ((PebbleLog.getInitializationResult() != PebbleLog.InitResult.READY ||
                        !PebbleLog.getStatistics().getRecoveryFinished()) && SystemClock.elapsedRealtime() < until)
                    SystemClock.sleep(5);
                require(PebbleLog.getInitializationResult() == PebbleLog.InitResult.READY, "ready");
                before.addAll(segments());
                break;
            case "xlog":
                System.loadLibrary("c++_shared");
                System.loadLibrary("marsxlog");
                com.tencent.mars.xlog.Log.setLogImp(new Xlog());
                com.tencent.mars.xlog.Log.appenderOpen(Xlog.LEVEL_INFO, Xlog.AppednerModeAsync,
                        cache.getAbsolutePath(), files.getAbsolutePath(), "synthetic", 0);
                com.tencent.mars.xlog.Log.setConsoleLogOpen(false);
                break;
            case "logan":
                byte[] key = new byte[16], iv = new byte[16];
                SecureRandom random = new SecureRandom();
                random.nextBytes(key);
                random.nextBytes(iv);
                Logan.init(new LoganConfig.Builder().setCachePath(cache.getAbsolutePath()).setPath(files.getAbsolutePath())
                        .setEncryptKey16(key).setEncryptIV16(iv).build());
                break;
            case "logcat": break;
            default: throw new IllegalArgumentException("backend");
        }
    }
    private int write() {
        switch (backend) {
            case "pebble": return LogAdmission.i(TAG, message);
            case "logcat": return android.util.Log.i(TAG, message) >= 0 ? 0 : -1;
            case "xlog": com.tencent.mars.xlog.Log.i(TAG, message); return 0;
            default: Logan.w(message, 1); return 0;
        }
    }

    private final class Producer extends Thread {
        final long[] latency;
        final CountDownLatch start, done;
        final long end;
        int calls, ok, full;
        Throwable error;
        Producer(int capacity, CountDownLatch start, CountDownLatch done, long end) {
            latency = new long[capacity];
            this.start = start;
            this.done = done;
            this.end = end;
        }
        @Override public void run() {
            try {
                start.await();
                while (calls < latency.length && (seconds == 0 || SystemClock.elapsedRealtime() < end)) {
                    long t = System.nanoTime();
                    int status = write();
                    latency[calls++] = System.nanoTime() - t;
                    if (status == LogResult.ACCEPTED) ok++;
                    else if (status == LogResult.QUEUE_FULL) full++;
                    else throw new IllegalStateException("write_result=" + status);
                    if (seconds != 0) SystemClock.sleep(10);
                }
            } catch (Throwable e) { error = e; }
            finally { done.countDown(); }
        }
    }

    private static long javaBytes() {
        Runtime vm = Runtime.getRuntime();
        return vm.totalMemory() - vm.freeMemory();
    }
    private static long percentile(long[] samples, int value) {
        return samples[(int)(((long)samples.length * value + 99) / 100 - 1)];
    }
    private void flush() {
        if (backend.equals("pebble")) require(PebbleLog.flush(true, 30000) == PebbleLog.OperationResult.COMPLETED, "flush");
        if (backend.equals("xlog")) com.tencent.mars.xlog.Log.appenderFlushSync(true);
        if (backend.equals("logan")) Logan.f();
    }
    private JSONObject measure() throws Exception {
        require(threads == 1 || threads == 4, "threads");
        require(seconds == 0 || (seconds >= 300 && seconds <= 600), "duration");
        prepare();
        CountDownLatch start = new CountDownLatch(1), done = new CountDownLatch(threads);
        long end = SystemClock.elapsedRealtime() + seconds * 1000L;
        Producer[] workers = new Producer[threads];
        for (int i = 0; i < threads; i++) {
            workers[i] = new Producer(seconds == 0 ? 100000 / threads : seconds * 150 + 1024, start, done, end);
            workers[i].start();
        }
        long javaBefore = javaBytes(), nativeBefore = Debug.getNativeHeapAllocatedSize();
        long javaPeak = javaBefore, nativePeak = nativeBefore;
        long cpu = Process.getElapsedCpuTime(), begin = System.nanoTime();
        start.countDown();
        while (!done.await(20, TimeUnit.MILLISECONDS)) {
            javaPeak = Math.max(javaPeak, javaBytes());
            nativePeak = Math.max(nativePeak, Debug.getNativeHeapAllocatedSize());
        }
        long beforeFlush = System.nanoTime();
        flush();
        long finished = System.nanoTime();
        cpu = Process.getElapsedCpuTime() - cpu;
        int calls = 0, ok = 0, full = 0;
        for (Producer w : workers) {
            if (w.error != null) throw new IllegalStateException("producer", w.error);
            calls += w.calls; ok += w.ok; full += w.full;
        }
        require(seconds != 0 || calls == 100000, "attempt_count");
        long[] sorted = new long[calls];
        int offset = 0;
        for (Producer w : workers) {
            System.arraycopy(w.latency, 0, sorted, offset, w.calls);
            offset += w.calls;
        }
        Arrays.sort(sorted);
        JSONObject result = new JSONObject().put("backend", backend).put("abi", NativeSmoke.buildInfo())
                .put("page", Os.sysconf(OsConstants._SC_PAGESIZE)).put("threads", threads)
                .put("seconds", seconds).put("calls", calls).put("returned", ok).put("full", full)
                .put("p50ns", percentile(sorted,50)).put("p95ns", percentile(sorted,95)).put("p99ns", percentile(sorted,99))
                .put("elapsedMs", (finished-begin)/1000000).put("cpuMs", cpu).put("flushUs", (finished-beforeFlush)/1000)
                .put("javaPeak", javaPeak).put("nativePeak", nativePeak)
                .put("javaGrowth", javaPeak - javaBefore).put("nativeGrowth", nativePeak - nativeBefore)
                .put("returnedPerSecond", ok * 1e9 / (beforeFlush - begin))
                .put("cpuPercent", cpu * 1e8 / (finished - begin));
        if (backend.equals("pebble")) {
            PebbleLog.Statistics stats = PebbleLog.getStatistics();
            require(stats.getLastSynced() == ok && stats.getLastAccepted() == ok &&
                    stats.queueFull(Log.INFO) == full && calls == ok + full, "watermarks");
            require(PebbleLog.close(30000) == PebbleLog.OperationResult.COMPLETED, "close");
            Set<File> generated = segments();
            generated.removeAll(before);
            long[] counts = {0,0};
            for (File f : generated) {
                counts[1] += f.length();
                String reason = NativeBridge.nativeReadSegment(f.getAbsolutePath(), (seq,w,e,p,t,l,s,flags,tag,msg) -> {
                    if (p != Process.myPid() || l != Log.INFO || s != 1 || msg.length != 128 || msg[127] != 'x') return false;
                    counts[0]++;
                    return true;
                });
                require("complete".equals(reason), reason);
            }
            require(counts[0] == ok, "file_count");
            result.put("decoded", counts[0]).put("syncedPerSecond", counts[0] * 1e9 / (finished - begin))
                  .put("fileBytes",counts[1]).put("segments",generated.size())
                  .put("peakQueuedRecords",stats.getPeakQueuedRecords()).put("peakQueuedBytes",stats.getPeakQueuedBytes());
        } else if (!backend.equals("logcat")) {
            if (backend.equals("xlog")) com.tencent.mars.xlog.Log.appenderClose();
            long bytes = 0, limit = SystemClock.elapsedRealtime() + 5000;
            do {
                File[] output = files.listFiles();
                bytes = 0;
                if (output != null) for (File f : output) bytes += f.length();
                if (bytes == 0) SystemClock.sleep(25);
            } while (bytes == 0 && SystemClock.elapsedRealtime() < limit);
            require(bytes > 0, "no_comparison_file");
            result.put("fileBytes",bytes);
        }
        return result;
    }
    @Override public void onStart() {
        Bundle data = new Bundle();
        try { data.putString("measurement", measure().toString()); finish(Activity.RESULT_OK, data); }
        catch (Throwable error) {
            data.putString("failure", android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, data);
        }
    }
}
