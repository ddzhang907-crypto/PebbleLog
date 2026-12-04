package dev.pebblelog.internal

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.BadPaddingException
import javax.crypto.Cipher

internal object FrameCrypto {
    private var active: FrameKey? = null
    private var lastFrame = 0L
    @Volatile var lastWriteError: String? = null
        private set

    @Synchronized
    fun begin(directory: File): ByteArray {
        check(active == null)
        lastWriteError = null
        val key = try { FrameKeys.open(directory) } catch (e: FrameKeyException) {
            lastWriteError = "key_unavailable"
            throw e
        }
        active = key
        lastFrame = 0
        return key.descriptor.copyOf()
    }

    @Synchronized
    fun end() {
        active?.close()
        active = null
    }

    @Synchronized
    private fun writeCipher(descriptor: ByteArray, nonce: ByteArray, number: Long): Cipher {
        val key = active ?: throw FrameKeyException(KeyFailure.UNAVAILABLE)
        check(key.descriptor.contentEquals(descriptor) && number > lastFrame)
        lastFrame = number
        return key.cipher(Cipher.ENCRYPT_MODE, nonce)
    }

    @JvmStatic
    fun transform(encrypt: Boolean, file: ByteArray, envelope: ByteArray, input: ByteArray, output: ByteArray): Int {
        val outcome = try {
            val descriptorEnd = file.size - 4
            require(descriptorEnd >= 64 + FrameKeys.DESCRIPTOR_BYTES && envelope.size == 52)
            val descriptor = file.copyOfRange(descriptorEnd - FrameKeys.DESCRIPTOR_BYTES, descriptorEnd)
            val nonce = envelope.copyOfRange(40, 52)
            val operation = if (encrypt) {
                val frame = ByteBuffer.wrap(envelope).order(ByteOrder.LITTLE_ENDIAN).getLong(8)
                writeCipher(descriptor, nonce, frame)
            } else {
                FrameKeys.unwrap(descriptor).use { it.cipher(Cipher.DECRYPT_MODE, nonce) }
            }
            operation.updateAAD(file)
            operation.updateAAD(envelope)
            if (operation.doFinal(input, 0, input.size, output, 0) == output.size) 0 else 4
        } catch (e: FrameKeyException) {
            when (e.failure) {
                KeyFailure.MISSING -> 1
                KeyFailure.REJECTED -> 2
                KeyFailure.UNAVAILABLE -> 3
            }
        } catch (_: BadPaddingException) {
            4
        } catch (_: Exception) {
            3
        } finally {
            input.fill(0)
        }
        if (encrypt && outcome != 0) lastWriteError = when (outcome) {
            1 -> "key_missing"
            2 -> "key_rejected"
            4 -> "authentication_failed"
            else -> "key_unavailable"
        }
        return outcome
    }
}
