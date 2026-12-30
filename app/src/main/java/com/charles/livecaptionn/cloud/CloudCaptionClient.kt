package com.charles.livecaptionn.cloud

import com.charles.livecaptionn.BuildConfig
import com.charles.livecaptionn.comic.ComicAuthBlocked
import java.util.UUID

/** Only the configured HTTPS relay receives the input approved for this session. */
class CloudCaptionClient {
    internal val diagnostics = if (BuildConfig.DEBUG) CaptionConnectionDiagnostics() else null
    private val installation by lazy { UUID.randomUUID().toString() }
    private val relay by lazy { OpenAiCaptionTransport(BuildConfig.CAPTION_RELAY_ORIGIN) }
    val isAvailable = isRelayOrigin(BuildConfig.CAPTION_RELAY_ORIGIN)

    internal suspend fun translateComic(source: String, texts: List<String>): List<String> {
        if (!isAvailable) throw ComicAuthBlocked()
        return relay.translateComic(source, texts, installation)
    }

    internal fun createSession(
        task: CloudCaptionTask,
        language: String,
        onEvent: (CloudCaptionEvent) -> Unit,
    ): CloudCaptionSession = OpenAiCaptionSession(task, language, connect = { listener ->
        if (!isAvailable || language !in RELAY_LANGUAGES) OpenAiConnection.Rejected("config")
        else OpenAiConnection.Connected(relay.connect(task, language, installation, listener))
    }, onEvent = onEvent, diagnostics = diagnostics)
}
