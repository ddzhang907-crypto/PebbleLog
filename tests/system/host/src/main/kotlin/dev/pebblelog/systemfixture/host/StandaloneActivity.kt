package dev.pebblelog.systemfixture.host

import android.app.Activity
import android.content.*
import android.content.pm.ApplicationInfo
import android.os.*
import android.widget.TextView
import dev.pebblelog.*
import dev.pebblelog.system.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** Normal release entry point. Only this synthetic fixture exports the test activity. */
class StandaloneActivity : Activity() {
    private lateinit var tag: String
    private val peerPackage = "dev.pebblelog.systemfixture.peer"
    private val identified = CountDownLatch(1)
    private lateinit var source: Messenger
    private var pid = -1
    private var uid = -1
    private var launched = false
    private var bound = false
    private val binding = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, endpoint: IBinder) {
            source = Messenger(endpoint)
            val reply = Messenger(Handler(Looper.getMainLooper()) { msg ->
                if (msg.arg2 == msg.sendingUid) { pid = msg.arg1; uid = msg.sendingUid }
                identified.countDown()
                true
            })
            source.send(Message.obtain(null, 1).apply { replyTo = reply })
        }
        override fun onServiceDisconnected(name: ComponentName) {}
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        tag = intent.getStringExtra("tag").orEmpty()
        if (!tag.matches(Regex("PbS[0-9a-f]{12}"))) { finish(); return }
        setContentView(TextView(this).apply { text = "独立 R8 宿主验收" })
        bound = bindService(Intent().setComponent(ComponentName(peerPackage, peerPackage + ".SyntheticSource")),
            binding, Context.BIND_AUTO_CREATE)
    }

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (!focus || launched || !bound) return
        launched = true
        Thread(::exercise, "fixture-standalone").start()
    }

    private fun waitFor(condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 30000
        while (!condition() && SystemClock.elapsedRealtime() < until) Thread.sleep(30)
        check(condition())
    }

    private fun exercise() {
        try {
            check(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0 && Process.myUid() >= 10000)
            check(identified.await(5, TimeUnit.SECONDS) && pid > 0 && uid >= 10000 && uid != Process.myUid())
            check(SystemLogs.inspect(this) == SystemLogs.Access.GRANTED_UNCONFIRMED)
            check(PebbleLog.init(this, PebbleLog.Config.Builder().build()) == PebbleLog.InitResult.ENGINE_NOT_READY)
            waitFor { PebbleLog.getInitializationResult() == PebbleLog.InitResult.READY }
            val shown = CountDownLatch(1)
            lateinit var session: CaptureSession
            runOnUiThread {
                session = SystemCapture.request(this, SystemLogScope(peerPackage, pid, SystemLogBuffer.MAIN,
                    tag, setOf("READY"), 10000, 1), source)
                shown.countDown()
            }
            check(shown.await(5, TimeUnit.SECONDS))
            android.util.Log.i(tag, "FIXTURE_DIALOG " + session.state.name)
            waitFor { session.state == CaptureSession.State.CAPTURING }
            source.send(Message.obtain(null, 2).apply { data = Bundle().apply { putString("tag", tag) } })
            waitFor { session.state == CaptureSession.State.LIMIT_REACHED }
            check(session.accepted == 1 && PebbleLog.flush(true) == PebbleLog.OperationResult.COMPLETED)
            val done = CountDownLatch(1)
            var result: ExportResult? = null
            check(PebbleLog.exportLogs(this, ExportConfig(process = packageName)) { result = it; done.countDown() })
            check(done.await(15, TimeUnit.SECONDS))
            val file = requireNotNull(result?.file)
            try {
                val row = file.useLines { lines -> lines.map(::JSONObject).single { it.getString("tag") == tag } }
                check(row.getInt("source") == 6 && row.getString("message").startsWith("uid=" + uid + " pid=" + pid + " "))
                check(row.getString("message").endsWith(" buffer=main event=READY"))
            } finally { file.delete() }
            android.util.Log.i(tag, "FIXTURE_APP_PASS stored=1 source=6")
        } catch (e: Exception) {
            android.util.Log.e(tag, "FIXTURE_APP_FAILED " + e.javaClass.simpleName)
        } finally {
            PebbleLog.close()
            runOnUiThread { finish() }
        }
    }

    override fun onDestroy() {
        if (bound) unbindService(binding)
        super.onDestroy()
    }
}
