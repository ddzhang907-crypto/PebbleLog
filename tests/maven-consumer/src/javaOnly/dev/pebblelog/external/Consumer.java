package dev.pebblelog.external;

import android.content.Context;
import dev.pebblelog.LogAdmission;
import dev.pebblelog.LogResult;

final class Consumer {
    static int write(Context app) {
        if (LogAdmission.i("External", "java") != LogResult.ACCEPTED) throw new AssertionError("admission");
        return 1;
    }
}
