package dev.pebblelog.internal

internal fun interface RecordVisitor {
    fun onRecord(sequence: Long, wallMillis: Long, elapsedNanos: Long, pid: Int, tid: Int,
                 priority: Int, source: Int, flags: Int, tag: ByteArray, message: ByteArray): Boolean
}

internal fun interface SnapshotVisitor {
    fun onSnapshot(directory: String, name: String, fd: Int, length: Long): Boolean
}

internal object NativeBridge {
    // Private JNI values, independent of LogResult and of enum ordinals.
    const val INIT_ENGINE_NOT_READY = 1
    const val INIT_INVALID_ARGUMENT = 2
    const val INIT_OPEN_STORAGE = 3
    const val SOURCE_JAVA = 1

    @JvmStatic external fun nativeInit(config: ByteArray): Int
    @JvmStatic external fun nativeConfigure(settings: IntArray, names: Array<String>, levels: IntArray): Boolean
    @JvmStatic external fun nativeBeginIngress(): Boolean
    @JvmStatic external fun nativeAbortIngress()
    @JvmStatic external fun nativeOpen(privateRoot: String, cacheRoot: String, maxFileBytes: Int, maxStorageBytes: Long, retentionDays: Int, features: Int, descriptor: ByteArray?): Boolean
    @JvmStatic external fun nativeFlush(synchronous: Boolean, timeoutMillis: Long): Int
    @JvmStatic external fun nativeHookStats(): LongArray
    @JvmStatic external fun nativeHookProbe(arm: Boolean): Boolean
    @JvmStatic external fun nativeHookEnabled(enabled: Boolean): Boolean
    @JvmStatic external fun nativeStats(): LongArray
    @JvmStatic external fun nativeClose(timeoutMillis: Long): Int
    @JvmStatic external fun nativeExpireCache(privateRoot: String, cache: String)
    @JvmStatic external fun nativeSetStorageLimits(privateRoot: String, values: LongArray): Boolean
    @JvmStatic external fun nativeReserveStorage(privateRoot: String, cache: String, kind: Int, growth: Long): Int
    @JvmStatic external fun nativeStorageUsage(privateRoot: String, cache: String): LongArray?
    @JvmStatic external fun nativeLockStorage(directory: String, kind: Int): Int
    @JvmStatic external fun nativeSnapshot(collector: SnapshotVisitor): Boolean
    @JvmStatic external fun nativeInspect(path: String?, fd: Int, limit: Long, stem: String, process: String,
                                          visitor: RecordVisitor, range: LongArray): String
    @JvmStatic external fun nativeCopyEncrypted(path: String, stem: String, process: String, target: Int): String
    @JvmStatic external fun nativeReadSegment(path: String, visitor: RecordVisitor): String
    @JvmStatic external fun nativeWrite(priority: Int, tag: String, message: String, source: Int): Int
}
