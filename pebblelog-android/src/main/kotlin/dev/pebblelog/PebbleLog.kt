package dev.pebblelog

import android.content.Context
import android.os.Looper
import dev.pebblelog.internal.NativeBridge
import java.nio.ByteBuffer
import java.nio.ByteOrder

object PebbleLog {
    enum class InitResult { READY, ENGINE_NOT_READY, NATIVE_LOAD_FAILED, INVALID_ARGUMENT, STORAGE_FAILED, CLOSING, CLOSED }

    enum class OperationResult { COMPLETED, SCHEDULED, BUSY, TIMEOUT, CLOSED, FAILED }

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

    @Volatile
    private var opening = false

    @JvmStatic
    fun getInitializationResult(): InitResult? = initialization

    @JvmStatic
    @Synchronized
    fun init(context: Context?, config: Config?): InitResult {
        val app = context?.applicationContext ?: return InitResult.INVALID_ARGUMENT
        if (config == null) return InitResult.INVALID_ARGUMENT
        initialization?.let { if (it != InitResult.CLOSED) return it }
        val result = try {
            System.loadLibrary("pebblelog")
            when (NativeBridge.nativeInit(config.encode())) {
                NativeBridge.INIT_OPEN_STORAGE -> openInBackground(app)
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

    private fun openInBackground(app: Context): InitResult {
        opening = true
        val worker = Runnable {
            val result = try {
                if (NativeBridge.nativeOpen(app.noBackupFilesDir.absolutePath, 8 * 1024 * 1024))
                    InitResult.READY else InitResult.STORAGE_FAILED
            } catch (_: RuntimeException) {
                InitResult.STORAGE_FAILED
            } catch (_: LinkageError) {
                InitResult.NATIVE_LOAD_FAILED
            }
            // @JvmStatic synchronized init/close use the JVM class monitor.
            synchronized(PebbleLog::class.java) {
                initialization = result
                opening = false
            }
        }
        return try {
            Thread(worker, "PebbleLog-init").start()
            InitResult.ENGINE_NOT_READY
        } catch (_: OutOfMemoryError) {
            opening = false
            InitResult.STORAGE_FAILED
        } catch (_: SecurityException) {
            opening = false
            InitResult.STORAGE_FAILED
        }
    }

    private fun operation(value: Int) = when (value) {
        0 -> OperationResult.COMPLETED
        1 -> OperationResult.SCHEDULED
        2 -> OperationResult.BUSY
        3 -> OperationResult.TIMEOUT
        4 -> OperationResult.CLOSED
        else -> OperationResult.FAILED
    }

    @JvmStatic
    @JvmOverloads
    fun flush(synchronous: Boolean = false, timeoutMillis: Long = 5000): OperationResult {
        if (timeoutMillis < 0) return OperationResult.FAILED
        if (synchronous && Looper.myLooper() == Looper.getMainLooper()) return OperationResult.BUSY
        if (initialization == null || initialization == InitResult.CLOSED) return OperationResult.CLOSED
        return try { operation(NativeBridge.nativeFlush(synchronous, timeoutMillis)) }
        catch (_: LinkageError) { OperationResult.FAILED }
    }

    @JvmStatic
    @Synchronized
    @JvmOverloads
    fun close(timeoutMillis: Long = 5000): OperationResult {
        if (timeoutMillis < 0) return OperationResult.FAILED
        if (opening) return OperationResult.BUSY
        if (initialization == null || initialization == InitResult.CLOSED) return OperationResult.CLOSED
        val wait = if (Looper.myLooper() == Looper.getMainLooper()) 0 else timeoutMillis
        val result = try { operation(NativeBridge.nativeClose(wait)) }
        catch (_: LinkageError) { OperationResult.FAILED }
        initialization = if (result == OperationResult.TIMEOUT) InitResult.CLOSING else InitResult.CLOSED
        return result
    }

    @JvmSynthetic
    internal fun writeDebug(tag: String, message: String): Int {
        val state = initialization ?: return LogResult.NOT_READY
        if (opening) return LogResult.NOT_READY
        if (state == InitResult.CLOSING || state == InitResult.CLOSED) return LogResult.CLOSED
        if (state == InitResult.NATIVE_LOAD_FAILED || state == InitResult.STORAGE_FAILED) return LogResult.UNAVAILABLE
        return try {
            NativeBridge.nativeWrite(Log.DEBUG, tag, message, NativeBridge.SOURCE_JAVA)
        } catch (_: LinkageError) {
            // A mismatched library can load yet omit the write method.
            initialization = InitResult.NATIVE_LOAD_FAILED
            LogResult.UNAVAILABLE
        }
    }
}
