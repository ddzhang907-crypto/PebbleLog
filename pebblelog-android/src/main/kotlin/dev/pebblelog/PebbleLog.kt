package dev.pebblelog

import android.content.Context
import android.os.Looper
import dev.pebblelog.internal.NativeBridge
import java.nio.ByteBuffer
import java.nio.ByteOrder

object PebbleLog {
    enum class InitResult { READY, ENGINE_NOT_READY, NATIVE_LOAD_FAILED, INVALID_ARGUMENT, STORAGE_FAILED, CLOSING, CLOSED, CONFIG_CONFLICT }

    enum class OperationResult { COMPLETED, SCHEDULED, BUSY, TIMEOUT, CLOSED, FAILED }

    class Config private constructor(internal val maxFileSize: Int, internal val maxStorageSize: Long,
                                     internal val retentionDays: Int) {
        class Builder {
            private var fileBytes = 8 * 1024 * 1024
            private var storageBytes = 64L * 1024 * 1024
            private var days = 7
            fun setMaxFileSize(bytes: Int) = apply { fileBytes = bytes }
            fun setMaxStorageSize(bytes: Long) = apply { storageBytes = bytes }
            fun setRetentionDays(value: Int) = apply { days = value }
            fun build(): Config = Config(fileBytes, storageBytes, days)
        }

        internal fun valid() = maxFileSize >= 328102 && maxStorageSize >= maxFileSize && retentionDays in 1..36500
        internal fun matches(other: Config) = maxFileSize == other.maxFileSize &&
            maxStorageSize == other.maxStorageSize && retentionDays == other.retentionDays

        @JvmSynthetic
        internal fun encode(): ByteArray =
            ByteBuffer.allocate(Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(256 * 1024).array()
    }

    @Volatile
    private var initialization: InitResult? = null

    @Volatile
    private var opening = false
    private var closeRunning = false
    private var activeConfig: Config? = null

    @JvmStatic
    fun getInitializationResult(): InitResult? = initialization

    @JvmStatic
    @Synchronized
    fun init(context: Context?, config: Config?): InitResult {
        val app = context?.applicationContext ?: return InitResult.INVALID_ARGUMENT
        if (config == null || !config.valid()) return InitResult.INVALID_ARGUMENT
        initialization?.let {
            if (it != InitResult.CLOSED) return if (activeConfig?.matches(config) == true) it else InitResult.CONFIG_CONFLICT
        }
        activeConfig = config
        val result = try {
            System.loadLibrary("pebblelog")
            when (NativeBridge.nativeInit(config.encode())) {
                NativeBridge.INIT_OPEN_STORAGE -> openInBackground(app, config)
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

    private fun openInBackground(app: Context, config: Config): InitResult {
        opening = true
        val worker = Runnable {
            val result = try {
                if (NativeBridge.nativeOpen(app.noBackupFilesDir.absolutePath, config.maxFileSize, config.maxStorageSize, config.retentionDays))
                    InitResult.READY else InitResult.STORAGE_FAILED
            } catch (_: RuntimeException) {
                InitResult.STORAGE_FAILED
            } catch (_: LinkageError) {
                InitResult.NATIVE_LOAD_FAILED
            }
            // @JvmStatic synchronized init uses the JVM class monitor.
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

    class Statistics internal constructor(private val data: LongArray) {
        val lastAccepted get() = data[0]
        val lastWritten get() = data[1]
        val lastCommitted get() = data[2]
        val lastSynced get() = data[3]
        val queuedRecords get() = data[4]
        val queuedBytes get() = data[5]
        val activeBarriers get() = data[6]
        val writerFailed get() = data[7] != 0L
        val closing get() = data[8] != 0L
        val recoveredSegments get() = data[9]
        val partialSegments get() = data[10]
        val unrecognizedSegments get() = data[11]
        val lockedSegments get() = data[12]
        val recoveryErrors get() = data[13]
        val recoveryFinished get() = data[14] != 0L
        val cleanupErrors get() = data[23]
        fun queueFull(priority: Int): Long = if (priority in 2..7) data[15 + priority] else 0
    }

    @JvmStatic
    fun getStatistics(): Statistics? = try {
        if (initialization == null) null else Statistics(NativeBridge.nativeStats())
    } catch (_: LinkageError) { null }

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

    private fun closeNative(wait: Long) = try { operation(NativeBridge.nativeClose(wait)) }
        catch (_: LinkageError) { OperationResult.FAILED }

    private fun finishClose(result: OperationResult) {
        synchronized(PebbleLog::class.java) {
            closeRunning = false
            initialization = if (result == OperationResult.TIMEOUT) InitResult.CLOSING else InitResult.CLOSED
        }
    }

    @JvmStatic
    @JvmOverloads
    fun close(timeoutMillis: Long = 5000): OperationResult {
        if (timeoutMillis < 0) return OperationResult.FAILED
        synchronized(PebbleLog::class.java) {
            if (opening || closeRunning) return OperationResult.BUSY
            if (initialization == null || initialization == InitResult.CLOSED) return OperationResult.CLOSED
            closeRunning = true
            initialization = InitResult.CLOSING
        }
        val wait = if (Looper.myLooper() == Looper.getMainLooper()) 0 else timeoutMillis
        val result = closeNative(wait)
        if (result == OperationResult.TIMEOUT) {
            try {
                Thread({ finishClose(closeNative(Long.MAX_VALUE)) }, "PebbleLog-close").start()
            } catch (_: OutOfMemoryError) { finishClose(result) }
              catch (_: SecurityException) { finishClose(result) }
        } else finishClose(result)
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
