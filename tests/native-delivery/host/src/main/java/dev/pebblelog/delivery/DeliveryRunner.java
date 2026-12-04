package dev.pebblelog.delivery;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;

public final class DeliveryRunner extends Instrumentation {
    private static native int evaluate(String message);

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            if (BuildConfig.WITH_SDK) System.loadLibrary("pebblelog");
            System.loadLibrary("hostprobe");
            String message = "independent native host owns a long string!tail";
            int end = evaluate(message);
            if (end != message.indexOf('!') + 1) throw new AssertionError("returned " + end);
            result.putString("delivery", "PASS");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            result.putString("failure", failure.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
