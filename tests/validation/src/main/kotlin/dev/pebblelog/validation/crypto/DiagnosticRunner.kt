package dev.pebblelog.validation.crypto

import android.app.Activity
import android.app.Instrumentation
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import java.io.File

class DiagnosticRunner : Instrumentation() {
    private lateinit var run: String
    private lateinit var phase: String
    private fun folder(process: String) = File(targetContext.noBackupFilesDir, "pebblelog-diagnostics/p-" + Uri.encode(process))

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        run = requireNotNull(arguments.getString("run")).also { require(it.matches(Regex("validation-[0-9a-f]{12}"))) }
        phase = requireNotNull(arguments.getString("phase"))
        start()
    }

    private fun closeFixtureDialog() {
        val root = uiAutomation.rootInActiveWindow ?: return
        if (root.packageName != "android") return
        if (root.findAccessibilityNodeInfosByText("PebbleLog validation").isEmpty() &&
            root.findAccessibilityNodeInfosByText(targetContext.packageName).isEmpty()) return
        val close = root.findAccessibilityNodeInfosByViewId("android:id/aerr_close").firstOrNull()
            ?: root.findAccessibilityNodeInfosByViewId("android:id/button1").firstOrNull()
        close?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun crash() {
        for (mode in listOf("off", "plain", "encrypted", "restore")) {
            val suffix = when (mode) { "plain" -> "plainCrash"; "encrypted" -> "encryptedCrash"; else -> "diagnosticFixture" }
            val process = targetContext.packageName + ":" + suffix
            val folder = folder(process)
            val before = folder.listFiles()?.toSet().orEmpty()
            val uri = Uri.parse("content://" + targetContext.packageName + "." + suffix.lowercase())
            val reply = requireNotNull(targetContext.contentResolver.call(uri, mode, run, null))
            val pid = reply.getInt("pid")
            val lifetime = requireNotNull(reply.getBinder("lifetime"))
            check(pid > 0 && pid != android.os.Process.myPid())
            if (mode == "restore") continue
            val chain = File(targetContext.filesDir, run + "-" + mode + ".chain")
            val died = java.util.concurrent.CountDownLatch(1)
            try { lifetime.linkToDeath({ died.countDown() }, 0) } catch (_: android.os.RemoteException) { died.countDown() }
            val deadline = SystemClock.elapsedRealtime() + 18000
            while (died.count > 0 && SystemClock.elapsedRealtime() < deadline && lifetime.pingBinder()) {
                if (!died.await(200, java.util.concurrent.TimeUnit.MILLISECONDS) && chain.exists()) closeFixtureDialog()
            }
            check(died.count == 0L || !lifetime.pingBinder()) { mode + " child still alive" }
            check(chain.exists()) { mode + " prior handler marker missing" }
            check(chain.readText() == "called")
            val fresh = folder.listFiles().orEmpty().filter { it.extension == "pdiag" && it !in before }
            if (mode == "off") { check(fresh.isEmpty()); continue }
            val file = fresh.single()
            val bytes = file.readBytes()
            check(bytes[4].toInt() == if (mode == "encrypted") 1 else 0)
            if (mode == "encrypted") check(!String(bytes, Charsets.ISO_8859_1).contains(run))
            val data = JournalProbe.read(file)
            check(data.getString("kind") == "JAVA_CRASH" && data.getInt("pid") == pid)
            check(data.getString("process") == process && data.getLong("time") >= data.getLong("sessionStart"))
            check(data.getString("message").contains(run) && data.getString("message").contains("[redacted]"))
            check(data.getString("thread") == "pebble-crash-fixture" && data.getString("stack").contains("fixture cause"))
            check(!data.toString().contains("synthetic-private"))
        }
    }

    private fun watchdog() {
        val uri = Uri.parse("content://" + targetContext.packageName + ".diagnosticfixture")
        fun call(mode: String) = requireNotNull(targetContext.contentResolver.call(uri, "watchdog-" + mode, run, null))
        val root = folder(targetContext.packageName + ":diagnosticFixture")
        val before = root.listFiles().orEmpty().toSet()
        fun seen() = root.listFiles().orEmpty().filter { it.extension == "pdiag" && it !in before }.map {
            check(it.readBytes()[4].toInt() == 1)
            JournalProbe.read(it)
        }.sortedBy { it.getLong("time") }
        fun waitCount(n: Int) {
            val end = SystemClock.elapsedRealtime() + 12000
            while (seen().size < n && SystemClock.elapsedRealtime() < end) Thread.sleep(40)
            check(seen().size == n) { "expected " + n + " events" }
        }
        call("start")
        call("block")
        waitCount(2)
        val events = seen()
        check(events[0].getString("kind") == "SUSPECTED_ANR" && events[1].getString("kind") == "MAIN_RESPONSIVE")
        check(events[0].getString("mainStack").contains("sleep", ignoreCase = true))
        check(events[0].getString("episode") == events[1].getString("episode") && events[1].getLong("elapsedMs") >= 600)
        call("block")
        waitCount(3)
        call("stop")
        Thread.sleep(2600)
        check(seen().size == 3 && seen().last().getString("kind") == "SUSPECTED_ANR")
    }

    override fun onStart() {
        val result = Bundle()
        try {
            when (phase) {
                "crash" -> crash()
                "watchdog" -> watchdog()
                else -> error("unknown phase")
            }
            result.putString("diagnostics", "PASS")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("diagnostics", e.stackTraceToString().take(1600))
            finish(Activity.RESULT_CANCELED, result)
        }
    }
}
