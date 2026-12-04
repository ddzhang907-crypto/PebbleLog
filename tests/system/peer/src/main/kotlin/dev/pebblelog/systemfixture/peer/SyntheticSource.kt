package dev.pebblelog.systemfixture.peer

import android.app.Service
import android.content.Intent
import android.os.*
import android.util.Log

class SyntheticSource : Service() {
    private val handler = Handler(Looper.getMainLooper()) { msg ->
        if ("dev.pebblelog.systemfixture.host" !in packageManager.getPackagesForUid(msg.sendingUid).orEmpty())
            return@Handler true
        if (msg.what == 1) {
            msg.replyTo?.send(Message.obtain(null, 1, Process.myPid(), Process.myUid()))
            return@Handler true
        }
        val tag = msg.data.getString("tag").orEmpty()
        if (!tag.matches(Regex("PbS[0-9a-f]{12}"))) return@Handler true
        when (msg.what) {
            0x50424c -> {
                val nonce = msg.data.getString("nonce").orEmpty()
                if (nonce.matches(Regex("[0-9a-f-]{36}"))) {
                    Log.i(tag, "PB_EVENT BEFORE")
                    Log.i(tag, "PB_CHALLENGE " + nonce)
                }
            }
            2 -> {
                Log.i(tag + "X", "PB_EVENT WRONG_TAG")
                Log.i(tag, "PB_EVENT READY token=synthetic")
                Log.i(tag, "PB_EVENT UNKNOWN")
                Log.w(tag, "PB_EVENT READY")
            }
            3 -> Log.i(tag, "PB_EVENT AFTER_STOP")
            4 -> Process.killProcess(Process.myPid())
            5 -> Handler(Looper.getMainLooper()).postDelayed({ Log.i(tag, "PB_EVENT AFTER_STOP") }, 5500)
        }
        true
    }
    private val endpoint = Messenger(handler)
    override fun onBind(intent: Intent): IBinder = endpoint.binder
}
