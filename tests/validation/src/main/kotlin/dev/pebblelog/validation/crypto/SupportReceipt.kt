package dev.pebblelog.validation.crypto

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.TextView
import java.util.zip.ZipInputStream
import org.json.JSONObject

/** Independent recipient for the synthetic system Sharesheet test. */
class SupportReceipt : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val status = TextView(this)
        setContentView(status)
        val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (uri?.scheme != "content" || intent.action != Intent.ACTION_SEND) return
        Thread {
            val result = runCatching {
                ZipInputStream(requireNotNull(contentResolver.openInputStream(uri))).use { zip ->
                    var total = 0
                    var manifest: JSONObject? = null
                    var logs = false
                    val data = ByteArray(4096)
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val capture = java.io.ByteArrayOutputStream()
                        while (true) {
                            val n = zip.read(data)
                            if (n < 0) break
                            total += n
                            require(total <= 256 * 1024 * 1024)
                            if (entry.name == "coverage.json") {
                                require(capture.size() + n <= 1024 * 1024)
                                capture.write(data, 0, n)
                            }
                        }
                        if (entry.name == "logs.jsonl") logs = true
                        if (entry.name == "coverage.json") manifest = JSONObject(capture.toString("UTF-8"))
                    }
                    check(logs && requireNotNull(manifest).getLong("records") >= 2)
                }
                "Receipt PASS"
            }.getOrDefault("Receipt FAIL")
            runOnUiThread { status.text = result }
        }.start()
    }
}
