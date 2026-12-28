package org.iurl.litegallery

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and decrypts saved network server passwords using AES-256-GCM backed by an
 * Android Keystore secret key.
 *
 * The encoded format is Base64(NO_WRAP) over the 12-byte random IV followed by the GCM
 * ciphertext and 128-bit authentication tag.
 */
object ServerPasswordCipher {

    private const val TAG = "ServerPasswordCipher"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "litegallery_server_password_key"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val KEY_SIZE_BITS = 256
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8

    /** Hook for JVM unit tests where AndroidKeyStore is unavailable. */
    internal var secretKeySupplier: (create: Boolean) -> SecretKey? = ::loadKeystoreKey

    /**
     * Encrypts [plaintext] into a Base64 payload, preserving empty strings as empty without
     * touching the Keystore. Returns null if encryption fails.
     */
    fun encrypt(plaintext: String): String? {
        if (plaintext.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKeySupplier(true) ?: return null)
            val iv = cipher.iv
            if (iv == null || iv.size != GCM_IV_BYTES) {
                android.util.Log.e(TAG, "Unexpected GCM IV length: ${iv?.size}")
                return null
            }
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to encrypt server password")
            null
        }
    }

    /**
     * Decrypts a Base64 payload produced by [encrypt], preserving empty strings as empty without
     * touching the Keystore. Returns null if the payload is malformed or cannot be authenticated
     * with the current key (for example after restoring preferences onto another device).
     */
    fun decrypt(encodedPayload: String): String? {
        if (encodedPayload.isEmpty()) return ""
        return try {
            val raw = Base64.decode(encodedPayload, Base64.NO_WRAP)
            if (raw.size <= GCM_IV_BYTES + GCM_TAG_BYTES) return null
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_BITS, raw, 0, GCM_IV_BYTES)
            cipher.init(Cipher.DECRYPT_MODE, secretKeySupplier(false) ?: return null, spec)
            val plaintextBytes = cipher.doFinal(raw, GCM_IV_BYTES, raw.size - GCM_IV_BYTES)
            String(plaintextBytes, Charsets.UTF_8)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to decrypt server password")
            null
        }
    }

    @Synchronized
    private fun loadKeystoreKey(create: Boolean): SecretKey? {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        if (!create) return null
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_SIZE_BITS)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }
}
