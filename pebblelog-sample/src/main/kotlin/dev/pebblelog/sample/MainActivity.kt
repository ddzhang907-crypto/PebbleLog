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
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.ScrollView
import android.widget.Spinner
import dev.pebblelog.SupportBundle
import dev.pebblelog.SupportRequest
import java.io.IOException
import dev.pebblelog.Log as ProductLog
import dev.pebblelog.PebbleLog
import dev.pebblelog.internal.NativeSmoke

class MainActivity : Activity() {
    private lateinit var delivery: SupportDelivery
    private lateinit var save: Button
    private lateinit var share: Button
    private lateinit var status: TextView
    private lateinit var range: Spinner
    private lateinit var diagnostics: CheckBox
    private lateinit var trace: CheckBox
    private var pending: SupportRequest? = null
    private var savedUri: Uri? = null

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
        delivery = (lastNonConfigurationInstance as? SupportDelivery) ?: SupportDelivery()
        savedUri = savedInstanceState?.getString("uri")?.let(Uri::parse)
        range = Spinner(this).apply {
            contentDescription = "选择日志时间范围"
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("最近 1 小时", "最近 24 小时", "最近 7 天"))
            setSelection(savedInstanceState?.getInt("range", 1) ?: 1)
        }
        diagnostics = CheckBox(this).apply {
            text = "包含故障诊断"
            isChecked = savedInstanceState?.getBoolean("diagnostics") == true
        }
        trace = CheckBox(this).apply {
            text = "附上原始 Trace（可能含业务数据）"
            isEnabled = diagnostics.isChecked
            isChecked = isEnabled && savedInstanceState?.getBoolean("trace") == true
        }
        diagnostics.setOnCheckedChangeListener { _, checked ->
            trace.isEnabled = checked
            if (!checked) trace.isChecked = false
        }
        if (savedInstanceState?.containsKey("pendingEnd") == true) {
            pending = SupportRequest(savedInstanceState.getLong("pendingStart"), savedInstanceState.getLong("pendingEnd"),
                includeDiagnostics = diagnostics.isChecked, includeTraceData = trace.isChecked)
        }
        status = TextView(this).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        save = Button(this).apply {
            text = "选择位置并保存"
            setOnClickListener { chooseDestination() }
        }
        share = Button(this).apply {
            text = "分享已保存的文件"
            setOnClickListener { savedUri?.let(::shareDocument) }
        }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(TextView(context).apply { text = "保存支持日志"; textSize = 24f })
            addView(TextView(context).apply { text = "选择时间范围。ZIP 内的日志可由接收方直接阅读。" })
            addView(range)
            addView(diagnostics)
            addView(trace)
            addView(save)
            addView(status)
            addView(share)
            addView(output)
        }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(layout) })
        delivery.onChanged = ::renderDelivery
        renderDelivery()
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

    private fun chooseDestination() {
        val end = System.currentTimeMillis()
        val hours = listOf(1L, 24L, 168L)[range.selectedItemPosition]
        pending = SupportRequest(end - hours * 3600000L, end, includeDiagnostics = diagnostics.isChecked,
            includeTraceData = trace.isChecked)
        try {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/zip"
                putExtra(Intent.EXTRA_TITLE, "PebbleLog-" + end + ".zip")
            }, 41)
        } catch (_: ActivityNotFoundException) {
            pending = null
            delivery.message = "系统文件选择器不可用。"
        }
        renderDelivery()
    }

    @Deprecated("Platform Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 41) return
        val request = pending
        pending = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null || request == null) {
            delivery.message = "已取消保存。"
        } else {
            delivery.save(applicationContext, uri, request)
        }
        renderDelivery()
    }

    private fun renderDelivery() {
        delivery.lastSaved?.let { savedUri = it }
        status.text = delivery.message
        save.isEnabled = pending == null && !delivery.busy
        share.isEnabled = savedUri != null && !delivery.busy
    }

    private fun shareDocument(uri: Uri) {
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("PebbleLog", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "分享支持日志"))
        } catch (_: ActivityNotFoundException) { status.text = "没有可接收 ZIP 的应用。" }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("range", range.selectedItemPosition)
        out.putBoolean("diagnostics", diagnostics.isChecked)
        out.putBoolean("trace", trace.isChecked)
        out.putString("uri", savedUri?.toString())
        pending?.let { out.putLong("pendingStart", it.fromTime); out.putLong("pendingEnd", it.toTime) }
    }

    override fun onRetainNonConfigurationInstance(): Any = delivery

    override fun onDestroy() {
        delivery.onChanged = null
        super.onDestroy()
    }
}

private class SupportDelivery {
    var busy = false
        private set
    var lastSaved: Uri? = null
        private set
    var message = ""
    var onChanged: (() -> Unit)? = null

    fun save(app: android.content.Context, uri: Uri, request: SupportRequest) {
        if (busy) return
        busy = true
        message = "正在保存日志…"
        Thread({
            val result = try {
                val stream = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("destination")
                stream.use { SupportBundle.write(app, request, it) }
            } catch (_: Exception) { null }
            android.os.Handler(Looper.getMainLooper()).post {
                busy = false
                if (result == null) {
                    message = "保存失败，目标文件可能不完整。请重新选择位置。"
                } else {
                    lastSaved = uri
                    message = "已保存 " + result.records + " 条日志、" + result.events + " 个诊断事件。" +
                        if (result.gaps == 0) "覆盖完整。" else "有 " + result.gaps + " 项遗漏，详见 coverage.json。"
                }
                onChanged?.invoke()
            }
        }, "PebbleLog-save").start()
    }
}
