package dev.pebblelog.internal

import android.content.Context
import android.os.ParcelFileDescriptor
import dev.pebblelog.StorageLimit
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

internal class BudgetExceeded(val limit: StorageLimit) : IOException(limit.name)

internal object BudgetOutput {
    const val DIAGNOSTIC = 1
    const val EXPORT = 2

    fun <T> reserve(app: Context, category: Int, bytes: Long, write: () -> T): T {
        val fd = NativeBridge.nativeReserveStorage(app.noBackupFilesDir.absolutePath, app.cacheDir.absolutePath, category, bytes)
        if (fd < 0) throw BudgetExceeded(StorageLimit.from(-fd))
        return ParcelFileDescriptor.adoptFd(fd).use { write() }
    }

    fun createExport(app: Context, file: File) = reserve(app, 3, 0) { file.createNewFile() }

    fun text(app: Context, file: File) = object : OutputStream() {
        private val output = FileOutputStream(file)
        override fun write(value: Int) = reserve(app, EXPORT, 1) { output.write(value) }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (length > 0) reserve(app, EXPORT, length.toLong()) { output.write(bytes, offset, length) }
        }
        override fun close() = output.close()
    }.buffered(65536).writer(Charsets.UTF_8).buffered()
}
