package com.charles.livecaptionn.cloud

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class OpenAiKeyResult {
    SUCCESS,
    INVALID_KEY,
    STORAGE_FAILURE,
}

/** App-wide direct OpenAI connection owner. A saved key never starts a connection on its own. */
class CloudCaptionClient(context: Context) {
    private val store = OpenAiApiKeyStore(context.noBackupFilesDir)
    private val transport = OpenAiCaptionTransport()
    private val lock = Any()
    private val keyOperations = Mutex()
    private val activeSessions = mutableSetOf<OpenAiCaptionSession>()
    private var keyAvailable = store.hasStoredKey()
    private var editingKey = false

    val hasApiKey: Boolean get() = synchronized(lock) { keyAvailable && !editingKey }

    suspend fun saveApiKey(key: String): OpenAiKeyResult {
        val formatted = key.trim()
        if (!OPENAI_KEY_FORMAT.matches(formatted)) return OpenAiKeyResult.INVALID_KEY
        return editKey { store.storeKey(formatted) }
    }

    suspend fun removeApiKey(): OpenAiKeyResult = editKey(store::removeKey)

    /** The capture owner starts this only after the session's explicit audio-transfer consent. */
    fun createSession(
        task: CloudCaptionTask,
        language: String,
        onEvent: (CloudCaptionEvent) -> Unit,
    ): CloudCaptionSession {
        lateinit var session: OpenAiCaptionSession
        session = OpenAiCaptionSession(task, language, connect = { listener ->
            synchronized(lock) {
                if (language !in SUPPORTED_LANGUAGES) return@synchronized OpenAiConnection.Rejected("config")
                if (!keyAvailable || editingKey) return@synchronized OpenAiConnection.Rejected("auth")
                val credential = store.readKey()
                if (credential == null) {
                    keyAvailable = false
                    return@synchronized OpenAiConnection.Rejected("auth")
                }
                val safetyId = store.installationId() ?: return@synchronized OpenAiConnection.Rejected("config")
                val socket = transport.connect(task, credential, safetyId, listener)
                activeSessions += session
                OpenAiConnection.Connected(socket)
            }
        }, onEvent = onEvent, onTerminated = {
            synchronized(lock) { activeSessions.remove(session) }
        })
        return session
    }

    private suspend fun editKey(operation: () -> Boolean): OpenAiKeyResult = withContext(Dispatchers.IO) {
        keyOperations.withLock {
            val sessions = synchronized(lock) {
                editingKey = true
                activeSessions.toList()
            }
            try {
                sessions.forEach { it.onDisconnected("auth") }
                if (operation()) OpenAiKeyResult.SUCCESS else OpenAiKeyResult.STORAGE_FAILURE
            } finally {
                val available = store.hasStoredKey()
                synchronized(lock) {
                    keyAvailable = available
                    editingKey = false
                }
            }
        }
    }

    private companion object {
        val SUPPORTED_LANGUAGES = setOf("auto", "en", "ja")
    }
}
