package dev.pebblelog.external;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.util.Base64;
import dev.pebblelog.*;
import dev.pebblelog.support.EncryptedSupport;
import java.io.*;
import java.util.Arrays;
import java.util.Random;

public final class SupportRunner extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }

    private static byte[] publicKey(Context app, String name) throws IOException {
        try (InputStream in = app.getAssets().open(name)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[512];
            int n;
            while ((n = in.read(buffer)) != -1) bytes.write(buffer, 0, n);
            return bytes.toByteArray();
        }
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        try {
            Context app = getTargetContext();
            File cache = new File(app.getCacheDir(), "pebblelog-exports");
            String[] before = cache.list();
            PebbleLog.init(app, new PebbleLog.Config.Builder().setEncryptionEnabled(true).build());
            Random rng = new Random(71);
            for (int i = 0; i < 74; i++) {
                byte[] value = new byte[36000];
                rng.nextBytes(value);
                if (Log.i("Field", "case-" + i + "/" + Base64.encodeToString(value, Base64.NO_WRAP)) <= 0)
                    throw new AssertionError("admission");
                if (i % 4 == 3 && PebbleLog.flush(true, 15000) != PebbleLog.OperationResult.COMPLETED)
                    throw new AssertionError("sync");
            }
            if (PebbleLog.close(15000) != PebbleLog.OperationResult.COMPLETED) throw new AssertionError("close");
            File dir = app.getExternalFilesDir(null);
            for (String name : new String[]{"current", "next"}) {
                SupportRequest req = name.equals("current") ? new SupportRequest() : new SupportRequest(0, 1);
                try (OutputStream out = new FileOutputStream(new File(dir, name + ".pbse"))) {
                    SupportResult result = EncryptedSupport.write(app, req, publicKey(app, name + ".public"), out);
                    if (result.getStatus() != ExportStatus.COMPLETE || result.getRecords() != (name.equals("current") ? 74 : 0))
                        throw new AssertionError("coverage " + result);
                }
            }
            if (!Arrays.equals(before, cache.list())) throw new AssertionError("plaintext_cache");
            report.putString("external", "PASS " + PebbleLog.getVersion() + " encrypted=74");
            finish(Activity.RESULT_OK, report);
        } catch (Throwable error) {
            report.putString("failure", android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, report);
        }
    }
}
