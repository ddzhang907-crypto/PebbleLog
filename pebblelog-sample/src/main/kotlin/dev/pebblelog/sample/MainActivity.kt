package dev.pebblelog.sample

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.pebblelog.ExportConfig
import dev.pebblelog.Log as ProductLog
import dev.pebblelog.PebbleLog
import dev.pebblelog.internal.NativeSmoke

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val before = ProductLog.d("Sample", "before init")
        val init = PebbleLog.init(this, PebbleLog.Config.Builder().build())
        val app = applicationContext
        val result = try {
            val build = NativeSmoke.buildInfo()
            val pageSize = NativeSmoke.pageSize()
            val kotlinResult = NativeSmoke.subtract(3, 8)
            val javaResult = JavaInteropProbe.subtract(Int.MAX_VALUE, -1)
            val passed = Build.SUPPORTED_ABIS.any { build == "C++17/$it" } &&
                pageSize > 0 && pageSize == Os.sysconf(OsConstants._SC_PAGESIZE) &&
                kotlinResult == -5L && javaResult == 2147483648L
            val status = if (passed) "PASS" else "FAIL"
            "$status build=$build pageSize=$pageSize kotlin=$kotlinResult java=$javaResult"
        } catch (error: LinkageError) {
            "FAIL ${error.javaClass.simpleName}: ${error.message}"
        }
        Log.i("PebbleLogSmoke", result)
        val output = TextView(this).apply { text = "$result\n$init" }
        val exported = TextView(this)
        val export = Button(this).apply {
            text = "导出 JSONL"
            setOnClickListener {
                isEnabled = false
                if (!PebbleLog.exportLogs(app, ExportConfig()) { report ->
                    runOnUiThread {
                        if (!isDestroyed) {
                            exported.text = listOfNotNull(report.status.name, report.file?.absolutePath,
                                "导出记录 " + report.segments.sumOf { it.exportedRecords },
                                "有遗漏的段 " + report.segments.count { it.diagnostic != "complete" }).joinToString("\n")
                            isEnabled = true
                        }
                    }
                }) isEnabled = true
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(output)
            addView(export)
            addView(exported)
        })
        Thread({
            val deadline = SystemClock.elapsedRealtime() + 5000
            while (PebbleLog.getInitializationResult() == PebbleLog.InitResult.ENGINE_NOT_READY &&
                SystemClock.elapsedRealtime() < deadline) Thread.sleep(10)
            val javaInit = JavaInteropProbe.initialize(app)
            val kotlinWrite = ProductLog.i("Sample", "Kotlin")
            val javaWrite = JavaInteropProbe.writeInfo("Sample", "Java")
            val invalid = JavaInteropProbe.write(null, "invalid tag")
            val flush = PebbleLog.flush(true, 5000)
            val ingress = "pre=$before init=$javaInit kotlin=$kotlinWrite java=$javaWrite invalid=$invalid flush=$flush"
            Log.i("PebbleLogIngress", ingress)
            runOnUiThread { if (!isDestroyed) output.text = "$result\n$ingress" }
        }, "PebbleLog-sample").start()
    }
}
