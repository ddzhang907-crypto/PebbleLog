package dev.pebblelog.external;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import dev.pebblelog.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class Runner extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    @Override public void onStart() {
        Bundle out = new Bundle();
        try {
            android.content.Context app = getTargetContext();
            if (PebbleLog.init(app, new PebbleLog.Config.Builder().setLogcatEnabled(false).build())
                    != PebbleLog.InitResult.ENGINE_NOT_READY) throw new AssertionError("init");
            if (Log.i("External", "first") <= 0 || Log.d("External", null) >= 0) throw new AssertionError("facade");
            int expected = 1 + Consumer.write(app);
            if (PebbleLog.flush(true, 15000) != PebbleLog.OperationResult.COMPLETED) throw new AssertionError("sync");
            ArrayBlockingQueue<ExportResult> result = new ArrayBlockingQueue<>(1);
            if (!PebbleLog.exportLogs(app, new ExportConfig(), result::add)) throw new AssertionError("export");
            ExportResult exported = result.poll(15, TimeUnit.SECONDS);
            if (exported == null || exported.getStatus() != ExportStatus.COMPLETE) throw new AssertionError("coverage");
            long count = 0;
            for (SegmentCoverage segment : exported.getSegments()) count += segment.getExportedRecords();
            if (count != expected) throw new AssertionError("records=" + count + " expected=" + expected);
            try (java.io.InputStream notice = app.getAssets().open("pebblelog/notices/LZ4.txt")) {
                if (notice.read() < 0) throw new AssertionError("notice");
            }
            out.putString("external", "PASS " + PebbleLog.getVersion() + " records=" + count);
            finish(Activity.RESULT_OK, out);
        } catch (Throwable failure) {
            out.putString("error", android.util.Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED, out);
        }
    }
}
