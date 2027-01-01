package com.charles.livecaptionn.cloud

import com.charles.livecaptionn.BuildConfig
import com.charles.livecaptionn.comic.ComicAuthBlocked
import com.charles.livecaptionn.monetization.TimeWallet
import java.util.UUID

/** Only the configured HTTPS relay receives the input approved for this session. */
class CloudCaptionClient {
    internal val diagnostics = if (BuildConfig.DEBUG) CaptionConnectionDiagnostics() else null
    private val installation by lazy { UUID.randomUUID().toString() }
    private val relay by lazy { OpenAiCaptionTransport(BuildConfig.CAPTION_RELAY_ORIGIN, TimeWallet.enabled) }
    val isAvailable = isRelayOrigin(BuildConfig.CAPTION_RELAY_ORIGIN)

    internal fun captureAccount(): TranslationAccount? = if (!TimeWallet.enabled) null else TranslationAccount(
        current = { TimeWallet.state.value.takeIf { it.signedIn }?.accountId },
        loadToken = { TimeWallet.token() },
    )

    internal suspend fun translateComic(
        source: String, texts: List<String>, usage: ComicUsage?,
    ): List<String> {
        if (!isAvailable) throw ComicAuthBlocked()
        return relay.translateComic(source, texts, installation, usage)
    }

    internal fun createSession(
        task: CloudCaptionTask,
        language: String,
        account: TranslationAccount?,
        onEvent: (CloudCaptionEvent) -> Unit,
    ): CloudCaptionSession = OpenAiCaptionSession(task, language, connect = { listener ->
        if (!isAvailable || language !in RELAY_LANGUAGES) OpenAiConnection.Rejected("config")
        else OpenAiConnection.Connected(relay.connect(task, language, installation, listener, account))
    }, onEvent = onEvent, diagnostics = diagnostics)
}
