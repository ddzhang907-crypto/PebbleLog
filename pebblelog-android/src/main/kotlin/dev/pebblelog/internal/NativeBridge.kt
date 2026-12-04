package dev.pebblelog.internal

internal object NativeBridge {
    // Private JNI values, independent of LogResult and of enum ordinals.
    const val INIT_ENGINE_NOT_READY = 1
    const val INIT_INVALID_ARGUMENT = 2
    const val SOURCE_JAVA = 1

    @JvmStatic external fun nativeInit(config: ByteArray): Int
    @JvmStatic external fun nativeWrite(priority: Int, tag: String, message: String, source: Int): Int
}
