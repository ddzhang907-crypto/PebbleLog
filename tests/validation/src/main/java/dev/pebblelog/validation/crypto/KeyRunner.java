package dev.pebblelog.validation.crypto;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import dev.pebblelog.internal.FrameKey;
import dev.pebblelog.internal.FrameKeyException;
import dev.pebblelog.internal.FrameKeys;
import dev.pebblelog.internal.KeyFailure;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;

public final class KeyRunner extends Instrumentation {
    private String phase;
    private static final String ALIAS = "dev.pebblelog.frame-master.v1";
    private static final byte[] SAMPLE = "synthetic key fixture".getBytes(StandardCharsets.UTF_8);
    private static final byte[] NONCE = new byte[12]; // One encryption under a fresh test DEK.

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        phase = args.getString("phase");
        start();
    }

    private static void require(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void rejected(byte[] descriptor, KeyFailure failure) throws Exception {
        try (FrameKey ignored = FrameKeys.INSTANCE.unwrap(descriptor)) {
            throw new AssertionError("Unexpected key");
        } catch (Exception e) {
            require(e instanceof FrameKeyException && ((FrameKeyException)e).getFailure() == failure);
        }
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        try {
            require(getTargetContext().getPackageName().equals("dev.pebblelog.validation.crypto"));
            File folder = getTargetContext().getNoBackupFilesDir();
            File fixture = new File(folder, "wrapped-test.bin");
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if ("create".equals(phase)) {
                try (FrameKey first = FrameKeys.INSTANCE.open(folder);
                     FrameKey second = FrameKeys.INSTANCE.open(folder);
                     DataOutputStream out = new DataOutputStream(new FileOutputStream(fixture))) {
                    require(store.getKey(ALIAS, null).getEncoded() == null);
                    require(first.getDescriptor().length == 76);
                    require(!Arrays.equals(first.getDescriptor(), second.getDescriptor()));
                    out.write(first.getDescriptor());
                    out.write(first.cipher(Cipher.ENCRYPT_MODE, NONCE).doFinal(SAMPLE));
                    first.close();
                    try {
                        first.cipher(Cipher.ENCRYPT_MODE, NONCE);
                        throw new AssertionError("Closed session allowed");
                    } catch (IllegalStateException expected) { }
                }
            } else if ("read".equals(phase)) {
                byte[] descriptor = new byte[76];
                byte[] encrypted = new byte[SAMPLE.length + 16];
                try (DataInputStream in = new DataInputStream(new FileInputStream(fixture))) {
                    in.readFully(descriptor);
                    in.readFully(encrypted);
                    require(in.read() == -1);
                }
                try (FrameKey old = FrameKeys.INSTANCE.unwrap(descriptor)) {
                    require(Arrays.equals(SAMPLE, old.cipher(Cipher.DECRYPT_MODE, NONCE).doFinal(encrypted)));
                }
                for (int index : new int[]{0, 16, 28, 75}) {
                    byte[] changed = descriptor.clone();
                    changed[index] ^= 1;
                    rejected(changed, KeyFailure.REJECTED);
                }
                rejected(new byte[75], KeyFailure.REJECTED);
                store.deleteEntry(ALIAS);
                rejected(descriptor, KeyFailure.MISSING);
                require(!store.containsAlias(ALIAS));
                try (FrameKey replacement = FrameKeys.INSTANCE.open(folder)) {
                    rejected(descriptor, KeyFailure.REJECTED);
                }
                require(fixture.delete());
            } else throw new AssertionError("Unknown phase");
            report.putString("keys", "PASS");
            finish(Activity.RESULT_OK, report);
        } catch (Throwable t) {
            report.putString("keys", android.util.Log.getStackTraceString(t).substring(0,
                Math.min(1200, android.util.Log.getStackTraceString(t).length())));
            finish(Activity.RESULT_CANCELED, report);
        }
    }
}
