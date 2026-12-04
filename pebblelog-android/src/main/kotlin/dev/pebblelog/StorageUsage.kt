package dev.pebblelog

enum class StorageLimit {
    AVAILABLE, TOTAL_LIMIT, DIAGNOSTIC_LIMIT, EXPORT_LIMIT, DAMAGED_LIMIT, IO_ERROR, NO_SPACE;

    internal companion object {
        fun from(code: Int) = entries.getOrNull(code) ?: IO_ERROR
    }
}

data class StorageBudget @JvmOverloads constructor(
    val totalBytes: Long = 128L shl 20, val diagnosticBytes: Long = 16L shl 20,
    val exportBytes: Long = 32L shl 20, val damagedBytes: Long = 8L shl 20
)

/** Logical file bytes, including allocated mmap windows. lastOperation describes this process. */
data class StorageUsage(
    val totalBytes: Long, val logBytes: Long, val diagnosticBytes: Long,
    val exportBytes: Long, val damagedBytes: Long, val unclassifiedBytes: Long,
    val lastOperation: StorageLimit, val budget: StorageBudget
)
