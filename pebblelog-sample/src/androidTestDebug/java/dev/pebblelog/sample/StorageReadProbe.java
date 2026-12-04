package dev.pebblelog.sample;

import dev.pebblelog.internal.NativeBridge;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.assertEquals;

final class StorageReadProbe {
    static final class Record {
        long sequence, wall, mono;
        int pid, tid, priority, source, flags;
        byte[] tag, message;
    }

    static void verifyVanished(File enumerated, String stem, String process) {
        long[] range = {-1, -1};
        String reason = NativeBridge.nativeInspect(enumerated.getAbsolutePath(), -1, -1, stem, process,
                (s, w, e, p, t, level, source, flags, tag, message) -> { throw new AssertionError(); }, range);
        assertEquals("vanished", reason);
        assertEquals(-1, range[0]);
        assertEquals(-1, range[1]);
    }

    static List<Record> read(File sealed) {
        List<Record> rows = new ArrayList<>();
        String status = NativeBridge.nativeReadSegment(sealed.getAbsolutePath(),
                (sequence, wall, mono, pid, tid, priority, source, flags, tag, message) -> {
                    Record r = new Record();
                    r.sequence = sequence;
                    r.wall = wall;
                    r.mono = mono;
                    r.pid = pid;
                    r.tid = tid;
                    r.priority = priority;
                    r.source = source;
                    r.flags = flags;
                    r.tag = tag;
                    r.message = message;
                    rows.add(r);
                    return true;
                });
        assertEquals("complete", status);
        return rows;
    }
}
