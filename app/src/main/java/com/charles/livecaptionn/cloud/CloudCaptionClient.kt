package com.charles.livecaptionn.cloud

import android.content.Context
import com.charles.livecaptionn.BuildConfig
import com.charles.livecaptionn.comic.ComicAuthBlocked
import com.charles.livecaptionn.monetization.BillingIntegrityProof
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class OpenAiKeyResult { SUCCESS, INVALID, STORAGE_FAILURE }

/** A stored key alone is never consent to bill that account, including on upgrades. */
class CloudCaptionClient(context: Context) {
    private val store = OpenAiApiKeyStore(context.noBackupFilesDir)
    private val preferences = context.getSharedPreferences("online_translation", Context.MODE_PRIVATE)
    private val keyOperations = Mutex()
    internal val diagnostics = if (BuildConfig.DEBUG) CaptionConnectionDiagnostics() else null
    private val installation by lazy { UUID.randomUUID().toString() } // Rotates with the app process.
    private val relayProof by lazy { BillingIntegrityProof(context.applicationContext) }
    private val relay by lazy {
        OpenAiCaptionTransport(BuildConfig.CAPTION_RELAY_ORIGIN) { hash -> relayProof.relayTokenFor(hash) }
    }
    private val personal by lazy { PersonalOpenAiTransport(store) }

    internal val canRepairPlay get() = relayProof.canRepair
    internal fun repairPlay(activity: android.app.Activity, done: (Boolean) -> Unit) {
        if (usesPersonalKey) done(false) else relayProof.repairWithPlay(activity, done)
    }

    val relayAvailable = isRelayOrigin(BuildConfig.CAPTION_RELAY_ORIGIN)
    val comicAvailable: Boolean get() = if (usesPersonalKey) hasApiKey else
        relayAvailable && BuildConfig.PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER > 0L

    @Volatile var hasApiKey: Boolean = store.hasStoredKey()
        private set
    @Volatile var usesPersonalKey: Boolean = preferences.getBoolean("personal", false)
        private set

    val isAvailable: Boolean get() = if (usesPersonalKey) hasApiKey else relayAvailable
    fun accepts(personalKey: Boolean): Boolean = personalKey == usesPersonalKey && isAvailable
    fun acceptsComic(personalKey: Boolean): Boolean = personalKey == usesPersonalKey && comicAvailable

    private fun select(personalKey: Boolean) {
        // This preference contains only the route, never the credential.
        preferences.edit().putBoolean("personal", personalKey).apply()
        usesPersonalKey = personalKey
    }

    suspend fun configurePersonalKey(enable: Boolean, value: String? = null): OpenAiKeyResult =
        withContext(Dispatchers.IO) {
            keyOperations.withLock {
                if (value != null) {
                    if (!enable || !validPersonalCredential(value)) return@withLock OpenAiKeyResult.INVALID
                    if (!store.savePersonalCredential(value)) return@withLock OpenAiKeyResult.STORAGE_FAILURE
                }
                hasApiKey = store.hasStoredKey()
                if (enable && !hasApiKey) return@withLock OpenAiKeyResult.STORAGE_FAILURE
                select(enable)
                OpenAiKeyResult.SUCCESS
            }
        }

    suspend fun removeApiKey(): OpenAiKeyResult = withContext(Dispatchers.IO) {
        keyOperations.withLock {
            if (!store.removeKey()) return@withLock OpenAiKeyResult.STORAGE_FAILURE
            hasApiKey = false
            select(false)
            OpenAiKeyResult.SUCCESS
        }
    }

    /** A fresh permission prompt is required before changing routes. Never retry on another account. */
    internal suspend fun translateComic(source: String, texts: List<String>, personalKey: Boolean): List<String> {
        if (!acceptsComic(personalKey)) throw ComicAuthBlocked()
        return if (personalKey) personal.translateComic(source, texts)
        else relay.translateComic(source, texts, installation)
    }

    internal fun createSession(
        task: CloudCaptionTask,
        language: String,
        personalKey: Boolean,
        onEvent: (CloudCaptionEvent) -> Unit,
    ): CloudCaptionSession = OpenAiCaptionSession(task, language, connect = { listener ->
        when {
            !accepts(personalKey) || language !in RELAY_LANGUAGES -> OpenAiConnection.Rejected("config")
            personalKey -> OpenAiConnection.Connected(personal.connect(task, listener))
            else -> OpenAiConnection.Connected(relay.connectPublic(task, language, installation, listener))
        }
    }, onEvent = onEvent, diagnostics = diagnostics, personalKey = personalKey)
}
