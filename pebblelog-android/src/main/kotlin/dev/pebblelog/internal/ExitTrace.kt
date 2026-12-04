package dev.pebblelog.internal

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

internal data class TraceSample(val status: String, val bytes: ByteArray? = null)

internal object ExitTrace {
    const val LIMIT = 1024 * 1024

    fun read(open: () -> InputStream?): TraceSample {
        return try {
            val input = open() ?: return TraceSample("not_provided")
            input.use {
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16384)
                while (out.size() <= LIMIT) {
                    val n = it.read(buffer, 0, minOf(buffer.size, LIMIT + 1 - out.size()))
                    if (n < 0) return if (out.size() == 0) TraceSample("empty")
                        else TraceSample("available", out.toByteArray())
                    if (n == 0) throw IOException("trace_no_progress")
                    if (out.size() + n > LIMIT) {
                        out.write(buffer, 0, LIMIT - out.size())
                        return TraceSample("truncated", out.toByteArray())
                    }
                    out.write(buffer, 0, n)
                }
                throw IOException("invalid_trace_size")
            }
        } catch (_: IOException) { TraceSample("read_error") }
          catch (_: SecurityException) { TraceSample("access_denied") }
    }
}
