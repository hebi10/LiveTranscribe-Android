package com.charles.livecaptionn.cloud

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal val OPENAI_KEY_FORMAT = Regex("sk-[A-Za-z0-9_-]{16,512}")
internal val OPENAI_INSTALLATION_ID_FORMAT = Regex("[a-f0-9]{32}")

/** The API credential record contains only authenticated ciphertext and its random IV. */
internal class OpenAiApiKeyStore(noBackupDirectory: File) {
    private val credentialFile = AtomicFile(File(noBackupDirectory, "openai-caption-key.bin"))
    private val installationFile = AtomicFile(File(noBackupDirectory, "openai-caption-installation-id"))

    fun hasStoredKey(): Boolean = storageOrNull {
        OpenAiKeyCipher.isRecord(credentialFile.readFully()) && androidKeyStore().containsAlias(KEY_ALIAS)
    } == true

    fun readKey(): String? = storageOrNull {
        val record = credentialFile.readFully()
        if (!OpenAiKeyCipher.isRecord(record)) return@storageOrNull null
        val key = androidKeyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: return@storageOrNull null
        val bytes = OpenAiKeyCipher.open(key, record)
        try {
            bytes.decodeToString().takeIf(OPENAI_KEY_FORMAT::matches)
        } finally {
            bytes.fill(0)
        }
    }

    fun storeKey(apiKey: String): Boolean = storageOrNull {
        val bytes = apiKey.encodeToByteArray()
        try {
            val record = OpenAiKeyCipher.seal(createOrReadKey(), bytes)
            credentialFile.writeAndVerify(record)
        } finally {
            bytes.fill(0)
        }
    } == true

    fun removeKey(): Boolean = storageOrNull {
        if (!credentialFile.writeAndVerify(ByteArray(0))) return@storageOrNull false
        val store = androidKeyStore()
        if (store.containsAlias(KEY_ALIAS)) store.deleteEntry(KEY_ALIAS)
        true
    } == true

    fun installationId(): String? = storageOrNull {
        val existing = try {
            installationFile.readFully().decodeToString()
        } catch (_: FileNotFoundException) {
            ""
        }
        if (OPENAI_INSTALLATION_ID_FORMAT.matches(existing)) return@storageOrNull existing
        val id = UUID.randomUUID().toString().replace("-", "")
        id.takeIf { installationFile.writeAndVerify(it.encodeToByteArray()) }
    }

    private fun androidKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun createOrReadKey(): SecretKey {
        (androidKeyStore().getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(KeyGenParameterSpec.Builder(
            KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }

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
