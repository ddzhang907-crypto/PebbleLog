package dev.pebblelog

import android.content.Context
import dev.pebblelog.internal.NativeBridge
import java.nio.ByteBuffer
import java.nio.ByteOrder

object PebbleLog {
    enum class InitResult { READY, ENGINE_NOT_READY, NATIVE_LOAD_FAILED, INVALID_ARGUMENT }

    class Config private constructor(private val maxMessageBytes: Int) {
        class Builder {
            fun build(): Config = Config(256 * 1024)
        }

        @JvmSynthetic
        internal fun encode(): ByteArray =
            ByteBuffer.allocate(Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(maxMessageBytes).array()
    }

    @Volatile
    private var initialization: InitResult? = null

    @JvmStatic
    @Synchronized
    fun init(context: Context?, config: Config?): InitResult {
        if (context?.applicationContext == null || config == null) return InitResult.INVALID_ARGUMENT
        initialization?.let { return it }
        val result = try {
            System.loadLibrary("pebblelog")
            when (NativeBridge.nativeInit(config.encode())) {
                NativeBridge.INIT_ENGINE_NOT_READY -> InitResult.ENGINE_NOT_READY
                NativeBridge.INIT_INVALID_ARGUMENT -> InitResult.INVALID_ARGUMENT
                else -> InitResult.NATIVE_LOAD_FAILED
            }
        } catch (_: LinkageError) {
            InitResult.NATIVE_LOAD_FAILED
        }
        if (result != InitResult.INVALID_ARGUMENT) initialization = result
        return result
    }

    @JvmSynthetic
    internal fun writeDebug(tag: String, message: String): Int {
        val state = initialization ?: return LogResult.NOT_READY
        if (state == InitResult.NATIVE_LOAD_FAILED) return LogResult.UNAVAILABLE
        return try {
            NativeBridge.nativeWrite(Log.DEBUG, tag, message, NativeBridge.SOURCE_JAVA)
        } catch (_: LinkageError) {
            // A mismatched library can load yet omit the write method.
            initialization = InitResult.NATIVE_LOAD_FAILED
            LogResult.UNAVAILABLE
        }
    }
}
