package dev.pebblelog.validation.crypto;

import dev.pebblelog.internal.DiagnosticJournal;
import dev.pebblelog.internal.ExitTrace;
import dev.pebblelog.internal.TraceSample;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.io.File;
import org.json.JSONObject;

public final class JournalProbe {
    private JournalProbe() { }
    public static void traceBoundaries() {
        if (!"not_provided".equals(ExitTrace.INSTANCE.read(() -> null).getStatus())) throw new AssertionError();
        if (!"empty".equals(ExitTrace.INSTANCE.read(() -> new ByteArrayInputStream(new byte[0])).getStatus()))
            throw new AssertionError();
        InputStream broken = new InputStream() { @Override public int read() throws IOException { throw new IOException(); } };
        if (!"read_error".equals(ExitTrace.INSTANCE.read(() -> broken).getStatus())) throw new AssertionError();
        for (int length : new int[]{7, ExitTrace.LIMIT, ExitTrace.LIMIT + 1}) {
            byte[] source = new byte[length];
            Arrays.fill(source, (byte) 105);
            TraceSample sample = ExitTrace.INSTANCE.read(() -> new ByteArrayInputStream(source));
            if (!(length > ExitTrace.LIMIT ? "truncated" : "available").equals(sample.getStatus()) ||
                !Arrays.equals(sample.getBytes(), Arrays.copyOf(source, Math.min(length, ExitTrace.LIMIT))))
                throw new AssertionError();
        }
    }
    public static JSONObject read(File file) { return DiagnosticJournal.read(file); }
}
