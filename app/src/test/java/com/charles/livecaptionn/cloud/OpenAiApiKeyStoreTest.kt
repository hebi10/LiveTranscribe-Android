package com.charles.livecaptionn.cloud

import java.security.GeneralSecurityException
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiApiKeyStoreTest {
    @Test
    fun encryptedRecordRoundTripsAndUsesANewIvForReplacement() {
        val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val plaintext = ("s" + "k-" + "A".repeat(24)).encodeToByteArray()
        val first = OpenAiKeyCipher.seal(key, plaintext)
        val second = OpenAiKeyCipher.seal(key, plaintext)

        assertTrue(OpenAiKeyCipher.isRecord(first))
        assertFalse(first.contentEquals(second))
        assertFalse(first.toString(Charsets.ISO_8859_1).contains(plaintext.decodeToString()))
        assertArrayEquals(plaintext, OpenAiKeyCipher.open(key, first))
        assertArrayEquals(plaintext, OpenAiKeyCipher.open(key, second))
    }

    @Test
    fun changedCiphertextAndWrongKeystoreKeyAreRejected() {
        val key = SecretKeySpec(ByteArray(32), "AES")
        val differentKey = SecretKeySpec(ByteArray(32) { 1 }, "AES")
        val sealed = OpenAiKeyCipher.seal(key, ("s" + "k-" + "A".repeat(24)).encodeToByteArray())
        val changed = sealed.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }

        assertThrows(GeneralSecurityException::class.java) { OpenAiKeyCipher.open(key, changed) }
        assertThrows(GeneralSecurityException::class.java) { OpenAiKeyCipher.open(differentKey, sealed) }
        assertFalse(OpenAiKeyCipher.isRecord(ByteArray(0)))
    }
}
