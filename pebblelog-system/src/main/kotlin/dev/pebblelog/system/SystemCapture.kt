package dev.pebblelog.system

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.os.*
import dev.pebblelog.LogResult
import dev.pebblelog.PebbleLog
import dev.pebblelog.SystemEventWriter
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

object SystemCapture {
    /** The source handles this Messenger message and logs "PB_CHALLENGE " plus the supplied nonce. */
    const val WHAT_CHALLENGE = 0x50424c
    private val active = AtomicReference<CaptureSession?>()

    @JvmStatic fun request(activity: Activity, scope: SystemLogScope, source: Messenger): CaptureSession {
        val session = CaptureSession(activity, scope, source)
        if (!active.compareAndSet(null, session)) session.end(CaptureSession.State.BUSY)
        else session.present()
        return session
    }

    internal fun release(session: CaptureSession) { active.compareAndSet(session, null) }
}

class CaptureSession internal constructor(activity: Activity, private val scope: SystemLogScope, private val source: Messenger) {
    enum class State { CONSENT_PENDING, VERIFYING, CAPTURING, BUSY, NOT_AUTHORIZED, NOT_FOREGROUND, CANCELED,
        SOURCE_UNAVAILABLE, UNCONFIRMED, STORAGE_UNAVAILABLE, ACCESS_LOST, EXPIRED, LIMIT_REACHED, STOPPED }

    private val app = activity.application
    @Volatile private var owner: Activity? = activity
    private val main = Handler(Looper.getMainLooper())
    private var dialog: AlertDialog? = null
    private var child: java.lang.Process? = null
    private var monitor: ScheduledExecutorService? = null
    private var startWall = 0L
    private var started = 0L
    private var uid = -1
    private val nonce = UUID.randomUUID().toString()
    private var linked = false
    private var registered = false
    @Volatile var state = State.CONSENT_PENDING
        private set
    @Volatile var accepted = 0
        private set
    @Volatile var filtered = 0
        private set
    @Volatile var dropped = 0
        private set
    private val death = IBinder.DeathRecipient { end(State.SOURCE_UNAVAILABLE) }
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityPaused(a: Activity) { if (a === owner) end(State.NOT_FOREGROUND) }
        override fun onActivityDestroyed(a: Activity) { if (a === owner) end(State.NOT_FOREGROUND) }
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityResumed(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
    }

    @Synchronized internal fun present() {
        val a = owner ?: return
        if (Looper.myLooper() != Looper.getMainLooper() || a.isFinishing || a.isDestroyed || !a.hasWindowFocus()) {
            end(State.NOT_FOREGROUND)
            return
        }
        if (SystemLogs.inspect(app) != SystemLogs.Access.GRANTED_UNCONFIRMED) { end(State.NOT_AUTHORIZED); return }
        if (PebbleLog.getInitializationResult() != PebbleLog.InitResult.READY) { end(State.STORAGE_UNAVAILABLE); return }
        try {
            @Suppress("DEPRECATION")
            uid = app.packageManager.getApplicationInfo(scope.packageName, 0).uid
            if (uid == Process.myUid() || scope.pid == Process.myPid() || !source.binder.isBinderAlive) {
                end(State.SOURCE_UNAVAILABLE)
                return
            }
            app.registerActivityLifecycleCallbacks(lifecycle)
            registered = true
            val body = "来源 " + scope.packageName + "（PID " + scope.pid + "）\n缓冲区 " + scope.buffer.argument +
                "，标签 " + scope.tag + "\n仅在本地保存以下事件代码及来源、时间：" + scope.codes.joinToString() +
                "\n最多 " + scope.durationMillis / 1000 + " 秒、" + scope.maxEvents + " 条。离开此页面即停止。"
            dialog = AlertDialog.Builder(a).setTitle("采集此来源的诊断事件？").setMessage(body)
                .setNegativeButton("取消") { _, _ -> end(State.CANCELED) }
                .setPositiveButton("同意本次采集") { _, _ -> begin() }
                .setOnCancelListener { end(State.CANCELED) }.show()
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) { end(State.SOURCE_UNAVAILABLE) }
          catch (_: RuntimeException) { end(State.SOURCE_UNAVAILABLE) }
    }

    @Synchronized private fun begin() {
        if (state != State.CONSENT_PENDING) return
        if (SystemLogs.inspect(app) != SystemLogs.Access.GRANTED_UNCONFIRMED) { end(State.ACCESS_LOST); return }
        state = State.VERIFYING
        startWall = System.currentTimeMillis()
        started = SystemClock.elapsedRealtime()
        try {
            source.binder.linkToDeath(death, 0)
            linked = true
            monitor = Executors.newSingleThreadScheduledExecutor { Thread(it, "PebbleLog-system-guard") }
            monitor!!.scheduleWithFixedDelay({ checkLive() }, 100, 200, TimeUnit.MILLISECONDS)
            Thread(::read, "PebbleLog-system-reader").start()
        } catch (_: RemoteException) { end(State.SOURCE_UNAVAILABLE) }
          catch (_: RuntimeException) { end(State.UNCONFIRMED) }
          catch (_: OutOfMemoryError) { end(State.UNCONFIRMED) }
    }

    @Synchronized private fun checkLive(): Boolean {
        if (state != State.VERIFYING && state != State.CAPTURING) return false
        val age = SystemClock.elapsedRealtime() - started
        val reason = when {
            app.checkSelfPermission(android.Manifest.permission.READ_LOGS) != android.content.pm.PackageManager.PERMISSION_GRANTED -> State.ACCESS_LOST
            !source.binder.isBinderAlive -> State.SOURCE_UNAVAILABLE
            PebbleLog.getInitializationResult() != PebbleLog.InitResult.READY -> State.STORAGE_UNAVAILABLE
            state == State.VERIFYING && age >= minOf(5500L, scope.durationMillis) -> State.UNCONFIRMED
            age >= scope.durationMillis -> State.EXPIRED
            else -> return true
        }
        end(reason)
        return false
    }

    private fun read() {
        try {
            if (!checkLive()) return
            val process = ProcessBuilder(scope.command(uid, startWall)).redirectErrorStream(true).start()
            synchronized(this) {
                if (!checkLive()) { process.destroy(); return }
                child = process
            }
            val msg = Message.obtain(null, SystemCapture.WHAT_CHALLENGE).apply {
                data = Bundle().apply { putString("nonce", nonce); putString("tag", scope.tag); putString("buffer", scope.buffer.argument) }
            }
            source.send(msg)
            process.inputStream.reader(Charsets.UTF_8).use { reader ->
                val input = SystemLogInput(reader)
                while (checkLive()) consume(input.next() ?: break)
            }
        } catch (_: RemoteException) { end(State.SOURCE_UNAVAILABLE) }
          catch (_: java.io.IOException) { end(State.UNCONFIRMED) }
          catch (_: RuntimeException) { end(State.UNCONFIRMED) }
          catch (_: OutOfMemoryError) { end(State.UNCONFIRMED) }
        finally { end(if (state == State.CAPTURING) State.ACCESS_LOST else State.UNCONFIRMED) }
    }

    @Synchronized private fun consume(line: String) {
        if (!checkLive()) return
        val entry = scope.parse(line, startWall, System.currentTimeMillis(), nonce) ?: return
        if (state == State.VERIFYING) {
            if (entry.isChallenge) state = State.CAPTURING
            return
        }
        val code = entry.code ?: return
        val priority = when (entry.level) { 'I' -> 4; 'W' -> 5; 'E' -> 6; else -> 7 }
        when (SystemEventWriter.write(priority, scope.tag, code, uid, scope.pid, entry.tid, entry.millis, scope.buffer.argument)) {
            LogResult.ACCEPTED -> accepted++
            LogResult.FILTERED -> filtered++
            LogResult.NOT_READY, LogResult.CLOSED, LogResult.UNAVAILABLE -> { dropped++; end(State.STORAGE_UNAVAILABLE) }
            else -> dropped++
        }
        if (accepted + filtered + dropped >= scope.maxEvents) end(State.LIMIT_REACHED)
    }

    fun stop() { end(State.STOPPED) }

    @Synchronized internal fun end(reason: State) {
        if (state != State.CONSENT_PENDING && state != State.VERIFYING && state != State.CAPTURING) return
        monitor?.shutdownNow()
        monitor = null
        child?.destroy()
        child = null
        if (linked) { runCatching { source.binder.unlinkToDeath(death, 0) }; linked = false }
        if (registered) { app.unregisterActivityLifecycleCallbacks(lifecycle); registered = false }
        val shown = dialog
        dialog = null
        if (shown != null) main.post { if (shown.isShowing) shown.dismiss() }
        owner = null
        SystemCapture.release(this)
        state = reason
    }
}
