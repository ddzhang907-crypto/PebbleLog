package dev.pebblelog.internal

import android.os.ParcelFileDescriptor
import java.io.File

internal object StorageLease {
    private const val EXPORT = 0
    private const val CLEANUP = 1
    private const val NAMES = 2

    private fun acquire(directory: File, kind: Int): ParcelFileDescriptor? {
        System.loadLibrary("pebblelog")
        val fd = NativeBridge.nativeLockStorage(directory.absolutePath, kind)
        return if (fd < 0) null else ParcelFileDescriptor.adoptFd(fd)
    }

    fun export(privateRoot: File) = acquire(privateRoot, EXPORT)
    fun cleanup(privateRoot: File) = acquire(privateRoot, CLEANUP)
    fun list(directory: File): Array<String>? = acquire(directory, NAMES)?.use { directory.list() }
}
