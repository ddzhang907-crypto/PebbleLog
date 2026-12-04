package dev.pebblelog

import android.content.Context
import android.os.Looper
import dev.pebblelog.internal.FrameCrypto
import dev.pebblelog.internal.FrameKeyException
import dev.pebblelog.internal.NativeBridge
import java.nio.ByteBuffer
import java.nio.ByteOrder

object PebbleLog {
    @JvmStatic fun getVersion(): String = BuildConfig.PEBBLELOG_VERSION

    enum class InitResult { READY, ENGINE_NOT_READY, NATIVE_LOAD_FAILED, INVALID_ARGUMENT, STORAGE_FAILED, CLOSING, CLOSED, CONFIG_CONFLICT, LOGCAT_ONLY, DISABLED, ENCRYPTION_UNAVAILABLE }

    enum class OperationResult { COMPLETED, SCHEDULED, BUSY, TIMEOUT, CLOSED, FAILED }

    internal data class Options(
        val fileSize: Int = 8 * 1024 * 1024, val storageSize: Long = 64L * 1024 * 1024,
        val days: Int = 7, val compression: Boolean = false, val encryption: Boolean = false, val crashCapture: Boolean = false, val watchdogMillis: Long = 0, val exitHistory: Boolean = false, val exitTrace: Boolean = false, val hook: Boolean = false, val minimum: Int = 0, val mirror: Boolean = true, val storage: Boolean = true,
        val records: Int = 8192, val bytes: Int = 4 * 1024 * 1024, val interval: Int = 1000,
        val exact: Map<String, Int> = emptyMap(), val prefixes: Map<String, Int> = emptyMap()
    )

    class Config private constructor(internal val options: Options) {
        class Builder {
            private var options = Options()
            fun setLiblogHookEnabled(enabled: Boolean) = apply { options = options.copy(hook = enabled) }
            fun setExitTraceEnabled(enabled: Boolean) = apply { options = options.copy(exitTrace = enabled) }
            fun setExitHistoryEnabled(enabled: Boolean) = apply { options = options.copy(exitHistory = enabled) }
            fun setWatchdogTimeoutMillis(value: Long) = apply { options = options.copy(watchdogMillis = value) }
            fun setCrashCaptureEnabled(enabled: Boolean) = apply { options = options.copy(crashCapture = enabled) }
            fun setEncryptionEnabled(enabled: Boolean) = apply { options = options.copy(encryption = enabled) }
            fun setCompressionEnabled(enabled: Boolean) = apply { options = options.copy(compression = enabled) }
            fun setMaxFileSize(bytes: Int) = apply { options = options.copy(fileSize = bytes) }
            fun setMaxStorageSize(bytes: Long) = apply { options = options.copy(storageSize = bytes) }
            fun setRetentionDays(value: Int) = apply { options = options.copy(days = value) }
            fun setMinLevel(level: Int) = apply { options = options.copy(minimum = level) }
            fun setLogcatEnabled(value: Boolean) = apply { options = options.copy(mirror = value) }
            fun setStorageEnabled(value: Boolean) = apply { options = options.copy(storage = value) }
            fun setQueueMaxRecords(value: Int) = apply { options = options.copy(records = value) }
            fun setQueueMaxBytes(value: Int) = apply { options = options.copy(bytes = value) }
            fun setFlushIntervalMs(value: Int) = apply { options = options.copy(interval = value) }
            fun setTagLevel(tag: String?, level: Int) = apply {
                options = options.copy(exact = options.exact + (tag.orEmpty() to level))
            }
            fun setTagPrefixLevel(prefix: String?, level: Int) = apply {
                options = options.copy(prefixes = options.prefixes + (prefix.orEmpty() to level))
            }
            fun build(): Config = Config(if (options.encryption) options.copy(mirror = false) else options)
        }

        internal fun valid(): Boolean = with(options) {
            (!exitTrace || exitHistory) && (watchdogMillis == 0L || watchdogMillis in 500L..60000L) &&
                (!(encryption || crashCapture || watchdogMillis > 0 || exitHistory || hook) || storage) && fileSize >= 328102 + (if (compression || encryption) 48 else 0) +
                (if (encryption) 104 else 0) && storageSize >= fileSize && days in 1..36500 &&
                (minimum == 0 || minimum in 2..8) && records in 1..65536 && bytes in 1..64 * 1024 * 1024 &&
                interval in 1..60000 && exact.size + prefixes.size <= 64 &&
                (exact.entries + prefixes.entries).all { (tag, level) ->
                    level in 2..8 && tag.length in 1..128 && tag.toByteArray().size <= 128 &&
                        Charsets.UTF_8.newEncoder().canEncode(tag)
                }
        }

        internal fun minimumFor(tag: String, default: Int): Int {
            options.exact[tag]?.let { return it }
            var limit = default
            var longest = 0
            for ((prefix, level) in options.prefixes) {
                if (prefix.length > longest && tag.startsWith(prefix)) {
                    limit = level
                    longest = prefix.length
                }
            }
            return limit
        }

        internal fun configure(minimum: Int): Boolean = with(options) {
            val mirrorFlag = if (mirror) 1 else 0
            val storageFlag = if (storage) 2 else 0
            val rules = exact.toList() + prefixes.map { it.key to -it.value }
            NativeBridge.nativeConfigure(intArrayOf(minimum, mirrorFlag or storageFlag, records, bytes, interval),
                rules.map { it.first }.toTypedArray(), rules.map { it.second }.toIntArray())
        }

        @JvmSynthetic
        internal fun encode(): ByteArray = ByteBuffer.allocate(Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(256 * 1024).array()
    }

    @Volatile
    private var initialization: InitResult? = null

    @Volatile
    private var opening = false
    private var closeRunning = false
    @Volatile private var activeConfig: Config? = null
    @Volatile private var activeMinimum = Log.INFO

    @JvmStatic
    fun getInitializationResult(): InitResult? = initialization

    @JvmStatic
    @Synchronized
    fun init(context: Context?, config: Config?): InitResult {
        val app = context?.applicationContext ?: return InitResult.INVALID_ARGUMENT
        if (config == null || !config.valid()) return InitResult.INVALID_ARGUMENT
        initialization?.let {
            if (it != InitResult.CLOSED) return if (activeConfig?.options == config.options) it else InitResult.CONFIG_CONFLICT
        }
        activeMinimum = if (config.options.minimum != 0) config.options.minimum else
            if (app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) Log.DEBUG else Log.INFO
        activeConfig = config
        val result = try {
            System.loadLibrary("pebblelog")
            val bridge = NativeBridge.nativeInit(config.encode())
            when {
                bridge == NativeBridge.INIT_INVALID_ARGUMENT -> InitResult.INVALID_ARGUMENT
                bridge != NativeBridge.INIT_OPEN_STORAGE && bridge != NativeBridge.INIT_ENGINE_NOT_READY -> InitResult.NATIVE_LOAD_FAILED
                !config.configure(activeMinimum) -> InitResult.INVALID_ARGUMENT
                bridge == NativeBridge.INIT_ENGINE_NOT_READY -> InitResult.ENGINE_NOT_READY
                config.options.storage -> openInBackground(app, config)
                config.options.mirror -> InitResult.LOGCAT_ONLY
                else -> InitResult.DISABLED
            }
        } catch (_: LinkageError) {
            InitResult.NATIVE_LOAD_FAILED
        }
        if (result != InitResult.INVALID_ARGUMENT) initialization = result
        return result
    }

    private fun openInBackground(app: Context, config: Config): InitResult {
        if (!NativeBridge.nativeBeginIngress()) return InitResult.STORAGE_FAILED
        opening = true
        val worker = Runnable {
            val result = try {
                val root = app.noBackupFilesDir
                val descriptor = if (config.options.encryption) FrameCrypto.begin(root) else null
                val features = (if (config.options.compression) 1 else 0) or (if (descriptor != null) 2 else 0)
                if (NativeBridge.nativeOpen(root.absolutePath, app.cacheDir.absolutePath, config.options.fileSize, config.options.storageSize,
                        config.options.days, features, descriptor)) InitResult.READY else InitResult.STORAGE_FAILED
            } catch (_: FrameKeyException) {
                InitResult.ENCRYPTION_UNAVAILABLE
            } catch (_: OutOfMemoryError) {
                if (config.options.encryption) InitResult.ENCRYPTION_UNAVAILABLE else InitResult.STORAGE_FAILED
            } catch (_: RuntimeException) {
                InitResult.STORAGE_FAILED
            } catch (_: LinkageError) {
                InitResult.NATIVE_LOAD_FAILED
            }
            if (result == InitResult.READY) {
                LogcatHook.start(config.options.hook)
                Diagnostics.start(app, config.options)
            }
            if (result != InitResult.READY) {
                NativeBridge.nativeAbortIngress()
                if (config.options.encryption) FrameCrypto.end()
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
            NativeBridge.nativeAbortIngress()
            opening = false
            InitResult.STORAGE_FAILED
        } catch (_: SecurityException) {
            NativeBridge.nativeAbortIngress()
            opening = false
            InitResult.STORAGE_FAILED
        }
    }

    class Statistics internal constructor(private val data: LongArray, val lastEncryptionError: String?) {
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
        val logcatFailures get() = data[24]
        val truncatedRecords get() = data[25]
        val peakQueuedRecords get() = data.getOrElse(26) { 0L }
        val peakQueuedBytes get() = data.getOrElse(27) { 0L }
        val compressionNanos get() = data.getOrElse(28) { 0L }
        val encryptionNanos get() = data.getOrElse(29) { 0L }
        fun queueFull(priority: Int): Long = if (priority in 2..7) data[15 + priority] else 0
    }

    /** Returns false when another export is running or a worker could not start. Callback runs off the main thread. */
    @JvmStatic
    fun exportLogs(context: Context, config: ExportConfig, callback: ExportCallback): Boolean =
        Exporter.start(context.applicationContext, config, callback)

    /** Replaces the shared disk limits atomically. Call on a worker thread. */
    @JvmStatic
    fun setStorageBudget(context: Context, budget: StorageBudget): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return false
        return try {
            System.loadLibrary("pebblelog")
            NativeBridge.nativeSetStorageLimits(context.applicationContext.noBackupFilesDir.absolutePath,
                longArrayOf(budget.totalBytes, budget.diagnosticBytes, budget.exportBytes, budget.damagedBytes))
        } catch (_: LinkageError) { false }
    }

    /** Takes a filesystem inventory on the calling worker thread. */
    @JvmStatic
    fun getStorageUsage(context: Context): StorageUsage? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        return try {
            System.loadLibrary("pebblelog")
            val app = context.applicationContext
            NativeBridge.nativeStorageUsage(app.noBackupFilesDir.absolutePath, app.cacheDir.absolutePath)?.let {
                StorageUsage(it[0], it[1], it[2], it[3], it[4], it[5], StorageLimit.from(it[6].toInt()),
                    StorageBudget(it[7], it[8], it[9], it[10]))
            }
        } catch (_: LinkageError) { null }
    }

    @JvmStatic
    fun getStatistics(): Statistics? = try {
        if (initialization == null) null else Statistics(NativeBridge.nativeStats(),
            if (activeConfig?.options?.encryption == true) FrameCrypto.lastWriteError else null)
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
            if (result != OperationResult.TIMEOUT) {
                Diagnostics.stop()
                FrameCrypto.end()
            }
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
            LogcatHook.stop()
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
    internal fun admission(priority: Int, tag: String?): Int {
        if (priority !in Log.VERBOSE..Log.ASSERT || tag.isNullOrEmpty() || tag.length > 65535)
            return LogResult.INVALID_ARGUMENT
        if (tag.length > 21845 && tag.toByteArray().size > 65535) return LogResult.INVALID_ARGUMENT
        val state = initialization ?: return LogResult.NOT_READY
        if (state == InitResult.CLOSING || state == InitResult.CLOSED) return LogResult.CLOSED
        val config = activeConfig ?: return LogResult.NOT_READY
        if (priority < config.minimumFor(tag, activeMinimum)) return LogResult.FILTERED
        if (state == InitResult.DISABLED || state == InitResult.ENCRYPTION_UNAVAILABLE ||
            ((state == InitResult.NATIVE_LOAD_FAILED || state == InitResult.STORAGE_FAILED) && !config.options.mirror))
            return LogResult.UNAVAILABLE
        return LogResult.ACCEPTED
    }

    @JvmSynthetic
    internal fun write(priority: Int, tag: String?, message: String?): Int {
        if (message == null) return LogResult.INVALID_ARGUMENT
        val result = admission(priority, tag)
        if (result != LogResult.ACCEPTED || tag == null) return result
        val state = initialization
        if (state == InitResult.NATIVE_LOAD_FAILED || state == InitResult.STORAGE_FAILED)
            return mirrorFallback(priority, tag, message)
        return try {
            NativeBridge.nativeWrite(priority, tag, message, NativeBridge.SOURCE_JAVA)
        } catch (_: LinkageError) {
            initialization = InitResult.NATIVE_LOAD_FAILED
            if (activeConfig?.options?.mirror == true) mirrorFallback(priority, tag, message) else LogResult.UNAVAILABLE
        }
    }
}
