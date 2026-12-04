package dev.pebblelog.systemfixture.host

import android.app.Instrumentation
import android.content.*
import android.os.*
import android.view.accessibility.AccessibilityNodeInfo
import dev.pebblelog.*
import dev.pebblelog.system.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject

internal class CaptureChecks(private val test: Instrumentation, private val tag: String) {
    private val app = test.targetContext
    private val peerPackage = "dev.pebblelog.systemfixture.peer"
    private lateinit var activity: ConsentActivity
    private lateinit var peer: Messenger
    private var pid = -1
    private var uid = -1
    private fun await(label: String, timeout: Long = 10000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeout
        while (!condition() && SystemClock.elapsedRealtime() < end) Thread.sleep(25)
        check(condition()) { "timeout: " + label }
    }
    private val connected = CountDownLatch(1)
    private val binding = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) { peer = Messenger(binder); connected.countDown() }
        override fun onServiceDisconnected(name: ComponentName) {}
    }

    private fun foreground() {
        activity = test.startActivitySync(Intent(app, ConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ConsentActivity
        await("foreground") { activity.hasWindowFocus() }
    }

    private fun connect() {
        foreground()
        check(app.bindService(Intent().setComponent(ComponentName(peerPackage, peerPackage + ".SyntheticSource")), binding, Context.BIND_AUTO_CREATE))
        check(connected.await(8, TimeUnit.SECONDS))
        val reply = CountDownLatch(1)
        val messenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
            pid = msg.arg1
            uid = msg.sendingUid
            check(msg.arg2 == uid)
            reply.countDown()
            true
        })
        peer.send(Message.obtain(null, 1).apply { replyTo = messenger })
        check(reply.await(5, TimeUnit.SECONDS) && pid != Process.myPid() && uid != Process.myUid() && uid >= 10000)
    }

    private fun open() {
        val cfg = PebbleLog.Config.Builder().setLogcatEnabled(true).build()
        check(PebbleLog.init(app, cfg) == PebbleLog.InitResult.ENGINE_NOT_READY)
        await("private writer") { PebbleLog.getInitializationResult() == PebbleLog.InitResult.READY }
        await("recovery") { PebbleLog.getStatistics()?.recoveryFinished == true }
    }

    private fun request(target: Int = pid, millis: Long = 8000, max: Int = 16,
                        buffer: SystemLogBuffer = SystemLogBuffer.MAIN): CaptureSession {
        await("consent activity") { activity.hasWindowFocus() }
        lateinit var session: CaptureSession
        test.runOnMainSync {
            session = SystemCapture.request(activity, SystemLogScope(peerPackage, target, buffer,
                tag, setOf("READY", "BEFORE", "WRONG_TAG", "AFTER_STOP"), millis, max), peer)
        }
        return session
    }

    private fun choose(session: CaptureSession, allow: Boolean) {
        check(session.state == CaptureSession.State.CONSENT_PENDING) { "dialog unavailable: " + session.state }
        val id = if (allow) "android:id/button1" else "android:id/button2"
        val automation = test.uiAutomation
        val info = automation.serviceInfo
        info.flags = info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo = info
        var button: AccessibilityNodeInfo? = null
        await("platform dialog button") {
            val root = automation.rootInActiveWindow
            button = if (root?.packageName == app.packageName) root.findAccessibilityNodeInfosByViewId(id).firstOrNull() else null
            button != null
        }
        check(button!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun waitFor(session: CaptureSession, state: CaptureSession.State) {
        await("session " + state + " (initial=" + session.state + ")") { session.state == state }
    }

    private fun emit(what: Int) = peer.send(Message.obtain(null, what).apply { data = Bundle().apply { putString("tag", tag) } })

    private fun events(): List<JSONObject> {
        check(PebbleLog.flush(true) == PebbleLog.OperationResult.COMPLETED)
        val latch = CountDownLatch(1)
        var result: ExportResult? = null
        check(PebbleLog.exportLogs(app, ExportConfig(process = app.packageName)) { result = it; latch.countDown() })
        check(latch.await(20, TimeUnit.SECONDS))
        val file = requireNotNull(result?.file)
        return try {
            file.useLines { lines -> lines.map(::JSONObject).filter { it.getString("tag") == tag }.toList() }
        } finally { check(file.delete()) }
    }

    fun afterRevoke(): String {
        open()
        try {
            val rows = events()
            check(rows.size == 1 && rows.single().getInt("source") == 6 &&
                rows.single().getString("message").endsWith(" event=READY")) { "post-revoke count " + rows.size }
            return "recovered_before_only"
        } finally { PebbleLog.close() }
    }

    fun liveRevoke(): String {
        open()
        connect()
        try {
            val session = request(millis = 45000)
            choose(session, true)
            waitFor(session, CaptureSession.State.CAPTURING)
            emit(2)
            await("baseline accepted") { session.accepted == 1 }
            check(PebbleLog.flush(true) == PebbleLog.OperationResult.COMPLETED)
            emit(5)
            android.util.Log.i(tag, "FIXTURE_READY " + pid + " " + uid)
            await("platform revocation", 35000) { session.state == CaptureSession.State.ACCESS_LOST }
            return "ACCESS_LOST"
        } finally {
            app.unbindService(binding)
            test.runOnMainSync { if (!activity.isFinishing) activity.finish() }
            PebbleLog.close()
        }
    }

    fun run(authorized: Boolean): String {
        open()
        connect()
        try {
            if (!authorized) {
                check(request().state == CaptureSession.State.NOT_AUTHORIZED)
                emit(2)
                check(events().isEmpty())
                return "no_records"
            }
            val canceled = request()
            choose(canceled, false)
            waitFor(canceled, CaptureSession.State.CANCELED)
            val wrong = request(target = pid + 100000, millis = 2000)
            choose(wrong, true)
            waitFor(wrong, CaptureSession.State.UNCONFIRMED)
            val wrongBuffer = request(millis = 2000, buffer = SystemLogBuffer.SYSTEM)
            choose(wrongBuffer, true)
            waitFor(wrongBuffer, CaptureSession.State.UNCONFIRMED)
            val session = request(max = 1)
            choose(session, true)
            waitFor(session, CaptureSession.State.CAPTURING)
            check(request().state == CaptureSession.State.BUSY)
            android.util.Log.i(tag, "PB_EVENT WRONG_TAG")
            emit(2)
            waitFor(session, CaptureSession.State.LIMIT_REACHED)
            check(session.accepted == 1 && session.dropped == 0 && session.filtered == 0)
            emit(3)
            val rows = events()
            check(rows.size == 1) { "retained count " + rows.size }
            val row = rows.single()
            check(row.getInt("source") == 6 && row.getInt("level") == 5 && row.getInt("pid") == Process.myPid())
            val body = row.getString("message")
            check(body.matches(Regex("uid=" + uid + " pid=" + pid + " tid=[0-9]+ at=[0-9]+ buffer=main event=READY")))
            val expires = request(millis = 2000)
            choose(expires, true)
            waitFor(expires, CaptureSession.State.CAPTURING)
            waitFor(expires, CaptureSession.State.EXPIRED)
            val stopped = request()
            choose(stopped, true)
            waitFor(stopped, CaptureSession.State.CAPTURING)
            stopped.stop()
            waitFor(stopped, CaptureSession.State.STOPPED)
            val paused = request()
            choose(paused, true)
            waitFor(paused, CaptureSession.State.CAPTURING)
            test.runOnMainSync { activity.finish() }
            waitFor(paused, CaptureSession.State.NOT_FOREGROUND)
            emit(3)
            check(events().size == 1)
            foreground()
            val died = request()
            choose(died, true)
            waitFor(died, CaptureSession.State.CAPTURING)
            emit(4)
            waitFor(died, CaptureSession.State.SOURCE_UNAVAILABLE)
            return "cross_uid=true stored=1 expiry=true foreground_stop=true source_death=true explicit_stop=true"
        } finally {
            app.unbindService(binding)
            test.runOnMainSync { if (!activity.isFinishing) activity.finish() }
            PebbleLog.close()
        }
    }
}
