package dev.pebblelog.sample

import android.content.Context
import dev.pebblelog.SupportBundle
import dev.pebblelog.SupportRequest
import java.io.OutputStream

internal object DeliveryFormat {
    const val mime = "application/zip"
    const val extension = ".zip"
    const val description = "选择时间范围。ZIP 内的日志可由接收方直接阅读。"
    fun write(app: Context, request: SupportRequest, output: OutputStream) = SupportBundle.write(app, request, output)
}
