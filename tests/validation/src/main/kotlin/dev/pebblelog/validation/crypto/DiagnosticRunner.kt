package dev.pebblelog.validation.crypto

import android.app.Activity
import android.app.Instrumentation
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import dev.pebblelog.*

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

    private fun awaitDeath(lifetime: android.os.IBinder, mode: String) {
        val died = java.util.concurrent.CountDownLatch(1)
        try { lifetime.linkToDeath({ died.countDown() }, 0) } catch (_: android.os.RemoteException) { died.countDown() }
        val deadline = SystemClock.elapsedRealtime() + 20000
        while (died.count > 0 && SystemClock.elapsedRealtime() < deadline && lifetime.pingBinder()) {
            if (!died.await(200, java.util.concurrent.TimeUnit.MILLISECONDS)) closeFixtureDialog()
        }
        check(died.count == 0L || !lifetime.pingBinder()) { mode + " child still alive" }
    }

    private fun crash(modes: List<String> = listOf("off", "plain", "encrypted", "restore")): Map<String, Int> {
        val pids = mutableMapOf<String, Int>()
        for (mode in modes) {
            val suffix = when (mode) { "plain" -> "plainCrash"; "encrypted" -> "encryptedCrash"; else -> "diagnosticFixture" }
            val process = targetContext.packageName + ":" + suffix
            val folder = folder(process)
            val before = folder.listFiles()?.toSet().orEmpty()
            val uri = Uri.parse("content://" + targetContext.packageName + "." + suffix.lowercase())
            val reply = requireNotNull(targetContext.contentResolver.call(uri, mode, run, null))
            val pid = reply.getInt("pid")
            val lifetime = requireNotNull(reply.getBinder("lifetime"))
            check(pid > 0 && pid != android.os.Process.myPid())
            pids[mode] = pid
            if (mode == "restore") continue
            val chain = File(targetContext.filesDir, run + "-" + mode + ".chain")
            awaitDeath(lifetime, mode)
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
        return pids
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

    private fun history() {
        val sdk = android.os.Build.VERSION.SDK_INT
        val pid = if (sdk >= 30) crash(listOf("plain")).getValue("plain") else -1
        val exit = if (sdk >= 30) {
            val manager = targetContext.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val deadline = SystemClock.elapsedRealtime() + 10000
            var found: android.app.ApplicationExitInfo? = null
            while (found == null && SystemClock.elapsedRealtime() < deadline) {
                found = manager.getHistoricalProcessExitReasons(targetContext.packageName, pid, 5).firstOrNull {
                    it.pid == pid && it.reason == android.app.ApplicationExitInfo.REASON_CRASH
                }
                if (found == null) Thread.sleep(50)
            }
            requireNotNull(found) { "missing platform exit for " + pid }.timestamp
        } else 0
        val cfg = PebbleLog.Config.Builder().setLogcatEnabled(false).setExitHistoryEnabled(true).setEncryptionEnabled(true).build()
        var first: ByteArray? = null
        repeat(2) {
            check(PebbleLog.init(targetContext, cfg) == PebbleLog.InitResult.ENGINE_NOT_READY)
            val deadline = SystemClock.elapsedRealtime() + 12000
            while ((PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY ||
                Diagnostics.getExitHistoryStatus() == ExitHistoryStatus.RUNNING) && SystemClock.elapsedRealtime() < deadline) Thread.sleep(10)
            val status = Diagnostics.getExitHistoryStatus()
            if (sdk < 30) check(status == ExitHistoryStatus.UNSUPPORTED)
            else {
                check(status == ExitHistoryStatus.COMPLETE) { status.toString() }
                val matching = folder(targetContext.packageName).listFiles().orEmpty().filter { it.name.startsWith("d-" + exit + "-") }
                val file = matching.single {
                    val record = JournalProbe.read(it)
                    record.getString("kind") == "PROCESS_EXIT" && record.getInt("pid") == pid &&
                        record.getString("reasonName") == "JAVA_CRASH" && record.getString("process").endsWith(":plainCrash")
                }
                val bytes = file.readBytes()
                check(bytes[4].toInt() == 1 && (first == null || first!!.contentEquals(bytes)))
                first = bytes
            }
            check(LogAdmission.i("DiagHistory", "synthetic") == LogResult.ACCEPTED)
            check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
        }
        if (sdk >= 30) {
            val uri = Uri.parse("content://" + targetContext.packageName + ".diagnosticfixture")
            check(targetContext.contentResolver.call(uri, "history-secondary", run, null)?.getString("state") == "SECONDARY_PROCESS")
        }
    }

    private fun exported(cfg: DiagnosticExportConfig): Pair<DiagnosticExportResult, List<org.json.JSONObject>> {
        val done = java.util.concurrent.CountDownLatch(1)
        var result: DiagnosticExportResult? = null
        check(Diagnostics.export(targetContext, cfg) { result = it; done.countDown() })
        check(done.await(25, java.util.concurrent.TimeUnit.SECONDS))
        val got = requireNotNull(result)
        val rows = got.file?.let { file ->
            val parsed = file.useLines { lines -> lines.map { org.json.JSONObject(it) }.toList() }
            check(file.delete())
            parsed
        }.orEmpty()
        return got to rows
    }

    private fun diagnosticExport(report: Bundle) {
        val begin = System.currentTimeMillis()
        val app = targetContext
        val cfg = PebbleLog.Config.Builder().setLogcatEnabled(false).build()
        check(PebbleLog.init(app, cfg) == PebbleLog.InitResult.ENGINE_NOT_READY)
        val limit = SystemClock.elapsedRealtime() + 10000
        while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY &&
            SystemClock.elapsedRealtime() < limit) Thread.sleep(5)
        check(LogAdmission.i("DiagPrior", run + "/other-process") == LogResult.ACCEPTED && PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
        val pid = crash(listOf("encrypted")).getValue("encrypted")
        val proc = app.packageName + ":encryptedCrash"
        val request = DiagnosticExportConfig(process = proc, pid = pid, fromTime = begin, maxContextRecords = 8)
        val early = exported(request)
        check(early.first.status == ExportStatus.PARTIAL && early.second.size == 1 &&
            early.second.first().getJSONArray("contextGaps").length() > 0) { "early " + early.first.status + " events=" + early.first.exportedEvents + " issues=" + early.first.issues }
        val uri = Uri.parse("content://" + app.packageName + ".encryptedcrash")
        requireNotNull(app.contentResolver.call(uri, "recover", run, null))
        val good = exported(request)
        val row = good.second.single()
        val ctx = row.getJSONArray("context")
        check(ctx.length() == 2 && row.getLong("contextOmitted") == 0L)
        check((0 until ctx.length()).all { ctx.getJSONObject(it).getInt("pid") == pid &&
            ctx.getJSONObject(it).getString("process") == proc })
        check(ctx.getJSONObject(0).getString("message") == run + "/earlier")
        check(ctx.getJSONObject(1).getString("message") == run + "/encrypted")
        check(!row.toString().contains("other-process"))
        val capped = exported(request.copy(maxContextRecords = 1))
        check(capped.first.status == ExportStatus.PARTIAL && capped.second.single().getLong("contextOmitted") == 1L)
        val after = row.getLong("time") + 1
        check(exported(request.copy(fromTime = after)).second.isEmpty())
        check(exported(request.copy(maxEvents = 0)).first.status == ExportStatus.INVALID_REQUEST)

        val folder = folder(proc)
        val original = folder.listFiles()!!.single { it.name.startsWith("d-" + row.getLong("time") + "-") }
        val corrupt = File(folder, "d-" + row.getLong("time") + "-" + java.util.UUID.randomUUID().toString().replace("-", "") + ".pdiag")
        check(corrupt.createNewFile())
        try {
            val bad = original.readBytes()
            bad[bad.lastIndex] = (bad.last().toInt() xor 1).toByte()
            corrupt.writeBytes(bad)
            val damaged = exported(request.copy(maxContextRecords = 0))
            check(damaged.first.status == ExportStatus.PARTIAL && damaged.first.issues.any { it.reason == "unreadable_diagnostic" })
            check(damaged.second.size == 1)
            val beforeCache = File(app.cacheDir, "pebblelog-exports").list()?.toSet()
            val bundle = java.io.ByteArrayOutputStream()
            val range = SupportRequest(begin, System.currentTimeMillis(), proc, includeDiagnostics = true)
            val support = SupportBundle.write(app, range, bundle)
            check(support.status == ExportStatus.PARTIAL && support.events == 1 && support.records == 2L && support.gaps > 0)
            val encoded = bundle.toByteArray()
            report.putString("supportZip", android.util.Base64.encodeToString(encoded, android.util.Base64.NO_WRAP))
            var failed = false
            val broken = object : java.io.OutputStream() {
                override fun write(value: Int): Unit = throw java.io.IOException("synthetic_destination")
            }
            try { SupportBundle.write(app, range, broken) } catch (_: java.io.IOException) { failed = true }
            check(failed)
            val retry = SupportBundle.write(app, range.copy(includeDiagnostics = false), java.io.ByteArrayOutputStream())
            check(retry.events == 0 && retry.records == 2L)
            check(File(app.cacheDir, "pebblelog-exports").list()?.toSet() == beforeCache)
        } finally { check(corrupt.delete()) }
        check(app.packageName == "dev.pebblelog.validation.crypto")
        java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry("dev.pebblelog.frame-master.v1") }
        val lost = exported(request.copy(maxContextRecords = 0))
        check(lost.first.status == ExportStatus.PARTIAL && lost.first.issues.any { it.reason == "key_missing" } && lost.second.isEmpty())
    }

    private fun trace(report: Bundle, anr: Boolean = false) {
        JournalProbe.traceBoundaries()
        val sdk = android.os.Build.VERSION.SDK_INT
        if (sdk < 30) return
        val pid = if (anr) {
            val intent = android.content.Intent(targetContext, AnrFixture::class.java)
                .addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND).putExtra("run", run)
            targetContext.sendOrderedBroadcast(intent, null)
            val entered = File(targetContext.filesDir, run + ".anr-pid")
            val limit = SystemClock.elapsedRealtime() + 10000
            while (entered.length() == 0L && SystemClock.elapsedRealtime() < limit) Thread.sleep(50)
            entered.readText().toInt()
        } else {
            val uri = Uri.parse("content://" + targetContext.packageName + ".encryptedcrash")
            val reply = requireNotNull(targetContext.contentResolver.call(uri, "native-exit", run, null))
            awaitDeath(requireNotNull(reply.getBinder("lifetime")), "native")
            reply.getInt("pid")
        }
        val reason = if (anr) android.app.ApplicationExitInfo.REASON_ANR else android.app.ApplicationExitInfo.REASON_CRASH_NATIVE
        val manager = targetContext.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        var exit: android.app.ApplicationExitInfo? = null
        val until = SystemClock.elapsedRealtime() + if (anr) 65000 else 22000
        while (exit == null && SystemClock.elapsedRealtime() < until) {
            exit = manager.getHistoricalProcessExitReasons(targetContext.packageName, pid, 5).firstOrNull {
                it.pid == pid && it.reason == reason
            }
            if (exit == null) { if (anr) closeFixtureDialog(); Thread.sleep(200) }
        }
        val platform = requireNotNull(exit) { "platform did not report requested exit reason " + reason }
        val expected = if (anr || sdk >= 31) platform.traceInputStream?.use { input ->
            val buf = ByteArray(1024 * 1024 + 1)
            var n = 0
            while (n < buf.size) {
                val count = input.read(buf, n, buf.size - n)
                if (count < 0) break
                check(count > 0)
                n += count
            }
            buf.copyOf(n)
        } else null
        val cfg = PebbleLog.Config.Builder().setLogcatEnabled(false).setEncryptionEnabled(true)
            .setExitHistoryEnabled(true).setExitTraceEnabled(true).build()
        check(PebbleLog.init(targetContext, cfg) == PebbleLog.InitResult.ENGINE_NOT_READY)
        val done = SystemClock.elapsedRealtime() + 20000
        while ((PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY ||
            Diagnostics.getExitHistoryStatus() == ExitHistoryStatus.RUNNING) && SystemClock.elapsedRealtime() < done) Thread.sleep(10)
        check(Diagnostics.getExitHistoryStatus() == ExitHistoryStatus.COMPLETE)
        val records = folder(targetContext.packageName).listFiles().orEmpty().filter {
            it.name.startsWith("d-" + platform.timestamp + "-")
        }.map(JournalProbe::read).filter { it.getInt("pid") == pid }
        val meta = records.single { it.getString("kind") == "PROCESS_EXIT" }
        val trace = records.single { it.getString("kind") == "EXIT_TRACE" }
        check(meta.getString("reasonName") == (if (anr) "ANR" else "NATIVE_CRASH") && trace.getString("eventId") == meta.getString("eventId"))
        val status = trace.getString("traceStatus")
        val required = when {
            !anr && sdk < 31 -> "unsupported_api"
            expected == null -> "not_provided"
            expected.isEmpty() -> "empty"
            expected.size > 1024 * 1024 -> "truncated"
            else -> "available"
        }
        check(status == required) { "platform/SDK trace mismatch " + required + "/" + status }
        if (expected != null && expected.isNotEmpty()) {
            val decoded = android.util.Base64.decode(trace.getString("dataBase64"), android.util.Base64.DEFAULT)
            check(decoded.contentEquals(expected.copyOf(minOf(expected.size, 1024 * 1024))))
        }
        val req = DiagnosticExportConfig(process = platform.processName, pid = pid, fromTime = platform.timestamp,
            toTime = platform.timestamp, maxContextRecords = 0)
        val metadataOnly = exported(req).second.single { it.getString("kind") == "EXIT_TRACE" }
        check(!metadataOnly.has("dataBase64"))
        if (expected != null && expected.isNotEmpty()) {
            val raw = exported(req.copy(includeTraceData = true)).second.single { it.getString("kind") == "EXIT_TRACE" }
            check(android.util.Base64.decode(raw.getString("dataBase64"), android.util.Base64.DEFAULT)
                .contentEquals(expected.copyOf(minOf(expected.size, 1024 * 1024))))
        }
        report.putString("trace", status + " bytes=" + trace.getInt("bytes"))
        check(PebbleLog.close() == PebbleLog.OperationResult.COMPLETED)
    }

    override fun onStart() {
        val result = Bundle()
        try {
            when (phase) {
                "crash" -> crash()
                "watchdog" -> watchdog()
                "history" -> history()
                "trace" -> trace(result)
                "system-anr" -> trace(result, true)
                "diag-export" -> diagnosticExport(result)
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
