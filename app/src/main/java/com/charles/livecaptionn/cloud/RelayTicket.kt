package com.charles.livecaptionn.cloud

import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONException
import org.json.JSONObject

internal val RELAY_LANGUAGES = setOf("auto", "en", "ja")
internal const val RELAY_TICKET_ATTEMPTS = 2
internal val RELAY_TICKET = Regex("[A-Za-z0-9_-]{43}")
private val relayOrigin = Regex("""https://(?:[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\.)+[a-zA-Z]{2,63}""")

internal fun isRelayOrigin(value: String): Boolean = value.length <= 261 && relayOrigin.matches(value)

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

internal fun relayRequestHash(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("livetranscribe-free-v1\nPOST\n/v1/free/ticket\n".encodeToByteArray())
    return digest.digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

internal fun readRelayTicket(body: String): String? = try {
    val response = JSONObject(body)
    if (response.length() != 1) null else (response.opt("ticket") as? String)?.takeIf(RELAY_TICKET::matches)
} catch (_: JSONException) {
    null
}

/** A single attestation. The SDK response stays inside the callback and is never logged. */
internal class RelayProof(val token: String, val rejected: suspend (offerRepair: Boolean) -> Unit)

internal sealed interface TicketResult {
    class Granted(val ticket: String) : TicketResult
    class Failed(val code: String, val renew: Boolean = false) : TicketResult
}

/** Never retry a definitive app, license, device or request rejection. */
internal fun ticketFailure(status: Int, action: String?, retryAfter: Boolean = false): TicketResult.Failed {
    if (status != 403) return TicketResult.Failed(captionHandshakeError(status, retryAfter))
    return when (action) {
        "account" -> TicketResult.Failed("play_account")
        "device" -> TicketResult.Failed("play_device")
        "app" -> TicketResult.Failed("play_app")
        "refresh" -> TicketResult.Failed("play_refresh", !retryAfter)
        // Older relays provide no classification. One fresh proof still needs full verification.
        null -> TicketResult.Failed("app_check", !retryAfter)
        else -> TicketResult.Failed("app_check")
    }
}

internal suspend fun issueTicket(
    task: CloudCaptionTask,
    language: String,
    installation: String,
    proof: suspend (String) -> RelayProof?,
    post: (ByteArray, String) -> TicketResult,
): TicketResult {
    var previous: Pair<RelayProof, TicketResult.Failed>? = null
    for (attempt in 0 until RELAY_TICKET_ATTEMPTS) {
        currentCoroutineContext().ensureActive()
        val body = ticketPayload(task, language, installation)
        val attestation = proof(relayRequestHash(body)) ?: run {
            currentCoroutineContext().ensureActive()
            // A fresh preparation can be throttled. Do not lose the SDK response that
            // still allows the user to repair the original rejection through Play.
            val (rejected, failure) = previous ?: return TicketResult.Failed("auth")
            rejected.rejected(true)
            return failure
        }
        currentCoroutineContext().ensureActive()
        val result = post(body, attestation.token)
        currentCoroutineContext().ensureActive()
        if (result !is TicketResult.Failed || result.code !in PLAY_TICKET_ERRORS) return result
        val retry = attempt + 1 < RELAY_TICKET_ATTEMPTS && result.renew
        attestation.rejected(!retry)
        if (!retry) return result
        previous = attestation to result
    }
    return TicketResult.Failed("app_check")
}

internal val PLAY_TICKET_ERRORS = setOf("app_check", "play_account", "play_app", "play_device", "play_refresh")
