package dev.pebblelog.sample

import android.content.Context
import dev.pebblelog.SupportRequest
import dev.pebblelog.support.EncryptedSupport
import java.io.OutputStream

internal object DeliveryFormat {
    const val mime = "application/octet-stream"
    const val extension = ".pbse"
    const val description = "选择时间范围。日志将使用开发方公钥加密，支持人员需用匹配的私钥打开。"
    fun write(app: Context, request: SupportRequest, output: OutputStream) =
        app.assets.open("support-recipient.pbkey").use { key -> EncryptedSupport.write(app, request, key.readBytes(), output) }
}
