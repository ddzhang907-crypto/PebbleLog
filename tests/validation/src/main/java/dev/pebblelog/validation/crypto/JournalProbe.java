package dev.pebblelog.validation.crypto;

import dev.pebblelog.internal.DiagnosticJournal;
import java.io.File;
import org.json.JSONObject;

public final class JournalProbe {
    private JournalProbe() { }
    public static JSONObject read(File file) { return DiagnosticJournal.read(file); }
}
