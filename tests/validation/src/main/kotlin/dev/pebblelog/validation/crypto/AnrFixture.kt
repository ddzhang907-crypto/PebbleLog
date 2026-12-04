package dev.pebblelog.validation.crypto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import java.io.File

class AnrFixture : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val run = intent.getStringExtra("run") ?: return
        if (!run.matches(Regex("validation-[0-9a-f]{12}")) || !isOrderedBroadcast) return
        File(context.filesDir, run + ".anr-pid").writeText(Process.myPid().toString())
        SystemClock.sleep(45000)
    }
}
