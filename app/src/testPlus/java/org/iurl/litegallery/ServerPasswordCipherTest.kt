package org.iurl.litegallery

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class ServerPasswordCipherTest {

    private val defaultSupplier = ServerPasswordCipher.secretKeySupplier

    private fun testKey(offset: Int) =
        SecretKeySpec(ByteArray(32) { idx -> (idx + offset).toByte() }, "AES")

    @Before
    fun setUp() {
        ServerPasswordCipher.secretKeySupplier = { testKey(0) }
    }

    @After
    fun tearDown() {
        ServerPasswordCipher.secretKeySupplier = defaultSupplier
    }

    @Test
    fun encryptAndDecrypt_preservesUnicodeAndSymbols() {
        val original = "P@ssw0rd! 密碼 €"
        val encoded = ServerPasswordCipher.encrypt(original)

        assertNotNull(encoded)
        assertNotEquals(original, encoded)
        assertFalse(encoded!!.contains(original))
        assertEquals(original, ServerPasswordCipher.decrypt(encoded))
    }

    @Test
    fun encrypt_usesFreshIvEachInvocation() {
        val first = ServerPasswordCipher.encrypt("same-password")
        val second = ServerPasswordCipher.encrypt("same-password")

        assertNotNull(first)
        assertNotNull(second)
        assertNotEquals(first, second)
    }

    @Test
    fun emptyPassword_shortCircuitsWithoutLoadingKey() {
        ServerPasswordCipher.secretKeySupplier = {
            throw AssertionError("Key supplier must not be called for empty passwords")
        }

        assertEquals("", ServerPasswordCipher.encrypt(""))
        assertEquals("", ServerPasswordCipher.decrypt(""))
    }

    @Test
    fun decrypt_returnsNullForWrongKeyOrCorruptedPayload() {
        val encoded = ServerPasswordCipher.encrypt("secret-value")!!

        ServerPasswordCipher.secretKeySupplier = { testKey(7) }
        assertNull(ServerPasswordCipher.decrypt(encoded))

        ServerPasswordCipher.secretKeySupplier = { testKey(0) }
        assertNull(ServerPasswordCipher.decrypt("!!!not-valid-base64!!!"))
        assertNull(ServerPasswordCipher.decrypt("c2hvcnQ="))
    }

    @Test
    fun decryptNeverRequestsKeyCreation() {
        val ciphertext = ServerPasswordCipher.encrypt("existing")!!
        ServerPasswordCipher.secretKeySupplier = { create ->
            assertFalse(create)
            null
        }
        assertNull(ServerPasswordCipher.decrypt(ciphertext))
    }

    @Test
    fun encrypt_returnsNullWhenKeystoreThrows() {
        ServerPasswordCipher.secretKeySupplier = {
            throw IllegalStateException("Keystore unavailable")
        }

        assertNull(ServerPasswordCipher.encrypt("secret-value"))
    }
}
