package com.charles.livecaptionn.cloud

import android.content.Context
import com.charles.livecaptionn.BuildConfig
import com.charles.livecaptionn.monetization.BillingIntegrityProof
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class OpenAiKeyResult { SUCCESS, STORAGE_FAILURE }

/** The optional legacy key can be removed, but is never decrypted or sent by this client. */
class CloudCaptionClient(context: Context) {
    private val legacyStore = OpenAiApiKeyStore(context.noBackupFilesDir)
    private val keyOperations = Mutex()
    internal val diagnostics = if (BuildConfig.DEBUG) CaptionConnectionDiagnostics() else null
    private val installation by lazy { UUID.randomUUID().toString() } // Rotates with the app process.
    private val relayProof by lazy { BillingIntegrityProof(context.applicationContext) }
    private val transport by lazy {
        OpenAiCaptionTransport(BuildConfig.CAPTION_RELAY_ORIGIN) { hash -> relayProof.relayTokenFor(hash) }
    }

    internal val canRepairPlay get() = relayProof.canRepair
    internal fun repairPlay(activity: android.app.Activity, done: (Boolean) -> Unit) =
        relayProof.repairWithPlay(activity, done)

    val isAvailable: Boolean = BuildConfig.PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER > 0L &&
        isRelayOrigin(BuildConfig.CAPTION_RELAY_ORIGIN)

    @Volatile
    var hasApiKey: Boolean = legacyStore.hasStoredKey()
        private set

    suspend fun removeApiKey(): OpenAiKeyResult = withContext(Dispatchers.IO) {
        keyOperations.withLock {
            if (!legacyStore.removeKey()) return@withLock OpenAiKeyResult.STORAGE_FAILURE
            hasApiKey = false
            OpenAiKeyResult.SUCCESS
        }
    }

    /** The comic service calls this only after separate screen and text-transfer consent. */
    internal suspend fun translateComic(source: String, texts: List<String>): List<String> {
        check(isAvailable)
        return transport.translateComic(source, texts, installation)
    }

    /** Only the capture owner may start this after explicit audio-transfer consent. */
    fun createSession(
        task: CloudCaptionTask,
        language: String,
        onEvent: (CloudCaptionEvent) -> Unit,
    ): CloudCaptionSession = OpenAiCaptionSession(task, language, connect = { listener ->
        if (!isAvailable || language !in RELAY_LANGUAGES) OpenAiConnection.Rejected("config")
        else OpenAiConnection.Connected(transport.connect(task, language, installation, listener))
    }, onEvent = onEvent, diagnostics = diagnostics)
}
