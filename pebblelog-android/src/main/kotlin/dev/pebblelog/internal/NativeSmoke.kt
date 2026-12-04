package dev.pebblelog.internal

/** Build and device verification only. */
object NativeSmoke {
    init {
        System.loadLibrary("pebblelog")
    }

    @JvmStatic external fun buildInfo(): String
    @JvmStatic external fun pageSize(): Long
    @JvmStatic external fun subtract(left: Int, right: Int): Long
}
