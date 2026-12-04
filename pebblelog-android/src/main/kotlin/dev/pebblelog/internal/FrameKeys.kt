package dev.pebblelog.internal

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal enum class KeyFailure { MISSING, REJECTED, UNAVAILABLE }
internal class FrameKeyException(val failure: KeyFailure) : GeneralSecurityException(failure.name)

internal class FrameKey(val descriptor: ByteArray, private val material: ByteArray) : Closeable {
    private var closed = false

    @Synchronized
    fun cipher(mode: Int, nonce: ByteArray): Cipher {
        check(!closed)
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(material, "AES"), GCMParameterSpec(128, nonce))
        }
    }

    @Synchronized
    override fun close() {
        material.fill(0)
        closed = true
    }
}

internal object FrameKeys {
    private const val ALIAS = "dev.pebblelog.frame-master.v1"
    const val DESCRIPTOR_BYTES = 76
    private val domain = "dev.pebblelog.frame-key.v1".toByteArray(Charsets.US_ASCII)
    private val random = SecureRandom()

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized
    private fun master(directory: File): SecretKey {
        RandomAccessFile(File(directory, ".pebblelog-keystore.lock"), "rw").use { file ->
            file.channel.lock().use {
                val existing = store().getKey(ALIAS, null) as? SecretKey
                if (existing != null) return existing
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                generator.init(KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true).build())
                return generator.generateKey()
            }
        }
    }

    fun open(directory: File): FrameKey {
        val raw = ByteArray(32)
        try {
            val id = ByteArray(16).also(random::nextBytes)
            random.nextBytes(raw)
            val wrap = Cipher.getInstance("AES/GCM/NoPadding")
            wrap.init(Cipher.ENCRYPT_MODE, master(directory))
            wrap.updateAAD(domain)
            wrap.updateAAD(id)
            val protected = wrap.doFinal(raw)
            check(wrap.iv.size == 12 && protected.size == 48)
            return FrameKey(id + wrap.iv + protected, raw)
        } catch (e: Exception) {
            raw.fill(0)
            throw FrameKeyException(KeyFailure.UNAVAILABLE)
        }
    }

    fun unwrap(descriptor: ByteArray): FrameKey {
        if (descriptor.size != DESCRIPTOR_BYTES) throw FrameKeyException(KeyFailure.REJECTED)
        try {
            val key = store().getKey(ALIAS, null) as? SecretKey ?: throw FrameKeyException(KeyFailure.MISSING)
            val unwrap = Cipher.getInstance("AES/GCM/NoPadding")
            unwrap.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, descriptor, 16, 12))
            unwrap.updateAAD(domain)
            unwrap.updateAAD(descriptor, 0, 16)
            val raw = unwrap.doFinal(descriptor, 28, 48)
            if (raw.size != 32) {
                raw.fill(0)
                throw FrameKeyException(KeyFailure.REJECTED)
            }
            return FrameKey(descriptor.copyOf(), raw)
        } catch (e: FrameKeyException) {
            throw e
        } catch (e: BadPaddingException) {
            throw FrameKeyException(KeyFailure.REJECTED)
        } catch (e: android.security.keystore.KeyPermanentlyInvalidatedException) {
            throw FrameKeyException(KeyFailure.REJECTED)
        } catch (e: Exception) {
            throw FrameKeyException(KeyFailure.UNAVAILABLE)
        }
    }
}
