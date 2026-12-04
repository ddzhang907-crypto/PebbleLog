package dev.pebblelog.internal

import dev.pebblelog.PebbleLog

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Process
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import javax.crypto.Cipher
import org.json.JSONObject

internal class DiagnosticJournal(private val app: Context, encrypted: Boolean) : Closeable {
    val process = processName(app)
    val started = System.currentTimeMillis()
    private val sequence = AtomicLong()
    private val key: FrameKey?
    private val privateRoot = app.noBackupFilesDir
    private val dir: File

    init {
        val root = File(app.noBackupFilesDir, ROOT)
        dir = File(root, "p-" + Uri.encode(process))
        check(root.canonicalFile == File(app.noBackupFilesDir.canonicalFile, ROOT) &&
            dir.canonicalFile == File(root.canonicalFile, dir.name) && (dir.isDirectory || dir.mkdirs()))
        key = if (encrypted) FrameKeys.open(app.noBackupFilesDir) else null
    }

    fun event(kind: String, time: Long = System.currentTimeMillis()): JSONObject = JSONObject()
        .put("schema", 1).put("sdk", PebbleLog.getVersion()).put("kind", kind).put("time", time)
        .put("pid", Process.myPid()).put("process", process).put("sessionStart", started)

    fun contains(time: Long, id: String) = File(dir, eventName(time, id)).isFile

    private fun eventName(time: Long, id: String) = ("d-" + time + "-" + id + ".pdiag").also { require(NAME.matches(it)) }

    fun record(event: JSONObject, id: String = UUID.randomUUID().toString().replace("-", "")): Boolean {
        val name = eventName(event.getLong("time"), id)
        val output = File(dir, name)
        if (output.exists()) return false
        val raw = event.toString().toByteArray(Charsets.UTF_8)
        require(raw.size <= MAX_PAYLOAD)
        val header: ByteArray
        val payload: ByteArray
        if (key == null) {
            header = MAGIC + byteArrayOf(0)
            payload = raw
        } else {
            val number = sequence.incrementAndGet()
            check(number > 0)
            val nonce = ByteBuffer.allocate(12).put(key.descriptor, 0, 4).putLong(number).array()
            header = MAGIC + byteArrayOf(1) + key.descriptor + nonce
            val cipher = key.cipher(Cipher.ENCRYPT_MODE, nonce)
            cipher.updateAAD(header)
            cipher.updateAAD(name.toByteArray(Charsets.US_ASCII))
            payload = try { cipher.doFinal(raw) } finally { raw.fill(0) }
        }
        val temp = File.createTempFile(".pbd-", ".pending", dir)
        try {
            BudgetOutput.reserve(app, BudgetOutput.DIAGNOSTIC, (header.size + payload.size + 4).toLong()) {
                FileOutputStream(temp).use { out ->
                    out.write(header)
                    out.write(payload)
                    val crc = CRC32().apply { update(header); update(payload) }.value.toInt()
                    out.write(ByteBuffer.allocate(4).putInt(crc).array())
                    out.fd.sync()
                }
            }
            if (!temp.renameTo(output)) throw IOException("diagnostic_publish")
        } finally { temp.delete() }
        StorageLease.cleanup(privateRoot)?.use { prune() }
        return true
    }

    private fun prune() {
        val files = dir.listFiles() ?: return
        val now = System.currentTimeMillis()
        var count = 0
        for (file in files.sortedByDescending { it.name }) {
            if (NAME.matches(file.name)) {
                if (++count > 32 || now - file.lastModified() > 7L * 86400000) file.delete()
            } else if (file.name.startsWith(".pbd-") && file.name.endsWith(".pending") &&
                now - file.lastModified() > 86400000L) file.delete()
        }
    }

    override fun close() { key?.close() }

    companion object {
        fun processName(app: Context): String = if (android.os.Build.VERSION.SDK_INT >= 28) android.app.Application.getProcessName()
            else (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).runningAppProcesses
                ?.firstOrNull { it.pid == Process.myPid() }?.processName ?: throw IOException("process_unavailable")

        const val ROOT = "pebblelog-diagnostics"
        private const val MAX_PAYLOAD = 2 * 1024 * 1024
        private val MAGIC = "PBD1".toByteArray(Charsets.US_ASCII)
        val NAME = Regex("d-[0-9]{1,19}-[a-f0-9]{32}\\.pdiag")

        @JvmStatic
        fun read(file: File): JSONObject {
            require(NAME.matches(file.name) && file.canonicalFile == File(file.parentFile!!.canonicalFile, file.name))
            val size = file.length()
            require(size in 10L..(MAX_PAYLOAD + 128L))
            val bytes = ByteArray(size.toInt())
            DataInputStream(file.inputStream()).use { it.readFully(bytes); require(it.read() == -1) }
            val end = bytes.size - 4
            require(bytes.copyOfRange(0, 4).contentEquals(MAGIC) &&
                CRC32().apply { update(bytes, 0, end) }.value.toInt() == ByteBuffer.wrap(bytes).getInt(end))
            val raw = when (bytes[4].toInt()) {
                0 -> bytes.copyOfRange(5, end)
                1 -> {
                    val nonceOffset = 5 + FrameKeys.DESCRIPTOR_BYTES
                    val body = nonceOffset + 12
                    require(end >= body + 16)
                    FrameKeys.unwrap(bytes.copyOfRange(5, nonceOffset)).use {
                        val cipher = it.cipher(Cipher.DECRYPT_MODE, bytes.copyOfRange(nonceOffset, body))
                        cipher.updateAAD(bytes, 0, body)
                        cipher.updateAAD(file.name.toByteArray(Charsets.US_ASCII))
                        cipher.doFinal(bytes, body, end - body)
                    }
                }
                else -> throw IOException("unknown_diagnostic_format")
            }
            return try {
                JSONObject(String(raw, Charsets.UTF_8)).also {
                    require(it.getInt("schema") == 1 && it.getString("kind").isNotEmpty() &&
                        it.getString("process").isNotEmpty() && it.getInt("pid") > 0 &&
                        it.getLong("time") == file.name.substringAfter("d-").substringBefore('-').toLong())
                }
            } finally { raw.fill(0) }
        }
    }
}
