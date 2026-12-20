package com.charles.livecaptionn.cloud

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The API credential record contains only authenticated ciphertext and its random IV. */
internal class OpenAiApiKeyStore(noBackupDirectory: File) {
    private val credentialFile = AtomicFile(File(noBackupDirectory, "openai-caption-key.bin"))

    fun hasStoredKey(): Boolean = storageOrNull {
        OpenAiKeyCipher.isRecord(credentialFile.readFully()) && androidKeyStore().containsAlias(KEY_ALIAS)
    } == true

    fun removeKey(): Boolean = storageOrNull {
        if (!credentialFile.writeAndVerify(ByteArray(0))) return@storageOrNull false
        val store = androidKeyStore()
        if (store.containsAlias(KEY_ALIAS)) store.deleteEntry(KEY_ALIAS)
        true
    } == true

    private fun androidKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun AtomicFile.writeAndVerify(bytes: ByteArray): Boolean {
        val output = startWrite()
        try {
            output.write(bytes)
            finishWrite(output)
        } catch (error: IOException) {
            failWrite(output)
            throw error
        }
        return readFully().contentEquals(bytes)
    }

    private inline fun <T> storageOrNull(operation: () -> T): T? = try {
        operation()
    } catch (_: IOException) {
        null
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: ProviderException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "live-transcribe-openai-key-v1"
    }
}

internal object OpenAiKeyCipher {
    private const val VERSION: Byte = 1
    private const val IV_BYTES = 12
    private const val TAG_BYTES = 16
    private const val PAYLOAD_OFFSET = 1 + IV_BYTES
    private val RECORD_PURPOSE = "live-transcribe:openai-key:v1".encodeToByteArray()

    fun isRecord(record: ByteArray): Boolean =
        record.size in (PAYLOAD_OFFSET + TAG_BYTES + 19)..(PAYLOAD_OFFSET + TAG_BYTES + 515) &&
            record[0] == VERSION

    fun seal(key: SecretKey, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv ?: throw GeneralSecurityException("Missing storage cipher IV")
        if (iv.size != IV_BYTES) throw GeneralSecurityException("Invalid storage cipher IV")
        cipher.updateAAD(RECORD_PURPOSE)
        return byteArrayOf(VERSION) + iv + cipher.doFinal(plaintext)
    }

    fun open(key: SecretKey, record: ByteArray): ByteArray {
        if (!isRecord(record)) throw GeneralSecurityException("Invalid encrypted credential record")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val parameters = GCMParameterSpec(TAG_BYTES * 8, record, 1, IV_BYTES)
        cipher.init(Cipher.DECRYPT_MODE, key, parameters)
        cipher.updateAAD(RECORD_PURPOSE)
        return cipher.doFinal(record, PAYLOAD_OFFSET, record.size - PAYLOAD_OFFSET)
    }
}
