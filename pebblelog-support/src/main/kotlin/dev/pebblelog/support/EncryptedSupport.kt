package dev.pebblelog.support

import android.content.Context
import android.os.Looper
import dev.pebblelog.SupportBundle
import dev.pebblelog.SupportRequest
import dev.pebblelog.SupportResult
import java.io.IOException
import java.io.OutputStream
import java.security.GeneralSecurityException

/** The host supplies a trusted, public-only recipient key and owns the destination. */
object EncryptedSupport {
    @JvmStatic @Throws(IOException::class, GeneralSecurityException::class)
    fun write(context: Context, request: SupportRequest, publicKey: ByteArray, destination: OutputStream): SupportResult {
        check(Looper.myLooper() != Looper.getMainLooper()) { "worker_thread_required" }
        var aborted = false
        val sink = object : OutputStream() {
            override fun write(value: Int) {
                if (aborted) throw IOException("export_aborted")
                destination.write(value)
            }
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (aborted) throw IOException("export_aborted")
                destination.write(bytes, offset, length)
            }
            override fun flush() = destination.flush()
            override fun close() = flush()
        }
        return Envelope.encrypt(publicKey, sink).use { encrypted ->
            var complete = false
            try {
                val result = SupportBundle.write(context, request, encrypted)
                complete = true
                result
            } finally { aborted = !complete }
        }
    }
}
