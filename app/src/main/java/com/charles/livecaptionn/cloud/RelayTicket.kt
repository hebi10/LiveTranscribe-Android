package com.charles.livecaptionn.cloud

import com.charles.livecaptionn.comic.ComicAuthBlocked
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject

internal val RELAY_LANGUAGES = setOf("auto", "en", "ja")
internal val RELAY_TICKET = Regex("[A-Za-z0-9_-]{43}")
private val relayOrigin = Regex("""https://(?:[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\.)+[a-zA-Z]{2,63}""")

internal fun isRelayOrigin(value: String): Boolean = value.length <= 261 && relayOrigin.matches(value)

/** Bound to the account that started this job. Never cache an ID token in a session. */
internal class TranslationAccount(
    private val current: () -> String?,
    private val loadToken: suspend () -> String?,
) {
    private val owner = current()
    val valid get() = !owner.isNullOrBlank() && owner == current()

    suspend fun bearer(): String {
        if (!valid) throw ComicAuthBlocked()
        val token = loadToken()
        if (!valid || token.isNullOrBlank() || token.any { it !in '!'..'~' }) throw ComicAuthBlocked()
        return "Bearer $token"
    }
}

internal enum class ComicUsageKind { COMIC, IMAGE }

internal class ComicUsage(
    val account: TranslationAccount,
    val kind: ComicUsageKind,
    val id: String = UUID.randomUUID().toString(),
) {
    init {
        val uuid = UUID.fromString(id)
        require(uuid.version() == 4 && uuid.variant() == 2 && uuid.toString() == id)
    }
}

internal fun ticketPayload(
    task: CloudCaptionTask, language: String, installation: String,
    nonce: String = UUID.randomUUID().toString(),
): ByteArray {
    require(language in RELAY_LANGUAGES)
    require(UUID.fromString(installation).toString() == installation)
    require(UUID.fromString(nonce).toString() == nonce)
    return JSONObject().put("task", task.name.lowercase()).put("language", language)
        .put("installation", installation).put("nonce", nonce).toString().encodeToByteArray()
}

internal fun readRelayTicket(body: String): String? = try {
    val response = JSONObject(body)
    if (response.length() != 1) null else (response.opt("ticket") as? String)?.takeIf(RELAY_TICKET::matches)
} catch (_: JSONException) {
    null
}

internal sealed interface TicketResult {
    class Granted(val ticket: String) : TicketResult
    class Failed(val code: String) : TicketResult
}
