package dev.pebblelog.external;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.Debug;
import android.os.Process;
import android.os.SystemClock;
import dev.pebblelog.*;
import dev.pebblelog.internal.DiagnosticJournal;
import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Four synthetic exit/trace pairs after encrypted logging, measured through the public export API. */
public final class FieldRunner extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    private static void expect(boolean v) { if (!v) throw new AssertionError(); }

    private static JSONObject measure(Context app) throws Exception {
        long begin = System.currentTimeMillis();
        char[] pad = new char[2048];
        Arrays.fill(pad, 'x');
        String body = new String(pad);
        PebbleLog.init(app,new PebbleLog.Config.Builder().setEncryptionEnabled(true).build());
        long[] checkpoint = new long[4];
        try (DiagnosticJournal journal = new DiagnosticJournal(app,true)) {
            for (int pair = 0; pair < 4; pair++) {
                for (int i = 0; i < 256; i++) {
                    expect(LogAdmission.i("Field", (pair*256+i)+"/"+body) == LogResult.ACCEPTED);
                    if (i%32 == 31) expect(PebbleLog.flush(true,10000) == PebbleLog.OperationResult.COMPLETED);
                }
                checkpoint[pair] = System.currentTimeMillis();
                for (String kind : new String[]{"PROCESS_EXIT","EXIT_TRACE"}) {
                    JSONObject event = journal.event(kind,checkpoint[pair]).put("sessionStart",begin).put("pair",pair);
                    expect(journal.record(event,UUID.randomUUID().toString().replace("-","")));
                }
                SystemClock.sleep(5);
            }
        }
        expect(PebbleLog.close(15000) == PebbleLog.OperationResult.COMPLETED);
        DiagnosticExportConfig scope = new DiagnosticExportConfig(app.getPackageName(),Process.myPid(),begin,
                System.currentTimeMillis(),16,600000,8,false);
        JSONArray timings = new JSONArray(), cpu = new JSONArray();
        for (int trial = 0; trial < 4; trial++) {
            ArrayBlockingQueue<DiagnosticExportResult> callback = new ArrayBlockingQueue<>(1);
            long tick = SystemClock.elapsedRealtimeNanos(), process = Process.getElapsedCpuTime();
            expect(Diagnostics.export(app,scope,callback::add));
            DiagnosticExportResult result = callback.poll(60,TimeUnit.SECONDS);
            long duration = (SystemClock.elapsedRealtimeNanos()-tick)/1000000;
            if (trial > 0) { timings.put(duration); cpu.put(Process.getElapsedCpuTime()-process); }
            expect(result != null && result.getExportedEvents()==8 && result.getOmittedEvents()==0 &&
                    result.getStatus()==ExportStatus.PARTIAL && result.getIssues().isEmpty());
            int count = 0;
            try (BufferedReader input = new BufferedReader(new InputStreamReader(new FileInputStream(result.getFile()),StandardCharsets.UTF_8))) {
                String line;
                while ((line=input.readLine())!=null) {
                    JSONObject event = new JSONObject(line);
                    int last = (event.getInt("pair")+1)*256;
                    expect(event.getJSONArray("context").length()==8 && event.getLong("contextOmitted")==last-8);
                    expect(event.getJSONArray("contextGaps").length()==0 && event.getLong("contextFrom")==begin);
                    for (int j = 0; j < 8; j++)
                        expect(event.getJSONArray("context").getJSONObject(j).getLong("sequence")==last-7+j);
                    count++;
                }
            } finally { expect(result.getFile().delete()); }
            expect(count==8);
        }
        return new JSONObject().put("records",1024).put("pairs",4).put("diagnosticMs",timings)
                .put("cpuMs",cpu).put("nativeHeap",Debug.getNativeHeapAllocatedSize());
    }

    @Override public void onStart() {
        Bundle out = new Bundle();
        try {
            out.putString("field",measure(getTargetContext()).toString());
            out.putString("external","PASS "+PebbleLog.getVersion());
            finish(Activity.RESULT_OK,out);
        } catch (Throwable error) {
            out.putString("failure",android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED,out);
        }
    }
}
