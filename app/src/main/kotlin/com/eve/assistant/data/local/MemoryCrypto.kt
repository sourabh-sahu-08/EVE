package com.eve.assistant.data.local

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.util.Base64 as JavaBase64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

sealed interface DecryptResult {
    data class Success(val plaintext: String) : DecryptResult
    data class KeyError(val reason: String) : DecryptResult
}

interface MemoryCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): DecryptResult
}

/**
 * Android Keystore AES-256-GCM cipher for encrypting personal memory payloads at rest.
 * The key lives strictly inside Android Keystore and never touches SharedPreferences, source code, or SQLite columns.
 */
class AndroidKeystoreMemoryCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) : MemoryCipher {

    override fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        }
        val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        return "$V1_PREFIX$ivB64:$ctB64"
    }

    override fun decrypt(ciphertext: String): DecryptResult {
        if (!ciphertext.startsWith(V1_PREFIX)) {
            return DecryptResult.KeyError("Unrecognized ciphertext envelope format.")
        }
        val payload = ciphertext.removePrefix(V1_PREFIX)
        val parts = payload.split(':', limit = 2)
        if (parts.size != 2) {
            return DecryptResult.KeyError("Corrupted encrypted memory payload.")
        }
        return try {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            DecryptResult.Success(String(cipher.doFinal(ct), Charsets.UTF_8))
        } catch (e: Exception) {
            DecryptResult.KeyError(e.localizedMessage ?: "Memory encryption key unavailable or invalidated.")
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_KEY_ALIAS = "eve_personal_memory_aes256"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val V1_PREFIX = "v1:"
    }
}

/**
 * Pure-JVM AES-256-GCM cipher using java.util.Base64 for deterministic encryption/key-loss tests.
 */
class JvmAesGcmMemoryCipher(
    private var secretKey: SecretKey = generateRandomKey()
) : MemoryCipher {

    override fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, secretKey)
        }
        val ivB64 = JavaBase64.getEncoder().encodeToString(cipher.iv)
        val ctB64 = JavaBase64.getEncoder().encodeToString(cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8)))
        return "v1:$ivB64:$ctB64"
    }

    override fun decrypt(ciphertext: String): DecryptResult {
        if (!ciphertext.startsWith("v1:")) {
            return DecryptResult.KeyError("Invalid envelope")
        }
        val parts = ciphertext.removePrefix("v1:").split(':', limit = 2)
        if (parts.size != 2) return DecryptResult.KeyError("Corrupted envelope")
        return try {
            val iv = JavaBase64.getDecoder().decode(parts[0])
            val ct = JavaBase64.getDecoder().decode(parts[1])
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            DecryptResult.Success(String(cipher.doFinal(ct), Charsets.UTF_8))
        } catch (e: Exception) {
            DecryptResult.KeyError(e.message ?: "AES-GCM decryption failed")
        }
    }

    fun rotateOrInvalidateKeyForTest() {
        secretKey = generateRandomKey()
    }

    companion object {
        fun generateRandomKey(): SecretKey {
            val gen = KeyGenerator.getInstance("AES")
            gen.init(256)
            return gen.generateKey()
        }
    }
}
