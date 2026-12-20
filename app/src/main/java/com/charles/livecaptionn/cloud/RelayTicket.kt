package com.charles.livecaptionn.cloud

import java.security.MessageDigest
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject

internal val RELAY_LANGUAGES = setOf("auto", "en", "ja")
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
