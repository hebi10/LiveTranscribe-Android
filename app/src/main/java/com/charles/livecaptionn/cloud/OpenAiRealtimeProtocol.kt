package com.charles.livecaptionn.cloud

import java.nio.ByteBuffer
import org.json.JSONObject

/** The relay validates each sequence number and counts only accepted 16 kHz mono PCM16. */
internal fun relayFrame(sequence: Int, bytes: ByteArray, length: Int): ByteArray? {
    if (sequence < 0 || length !in 2..minOf(bytes.size, 32_000) || length % 2 != 0) return null
    return ByteBuffer.allocate(4 + length).putInt(sequence).put(bytes, 0, length).array()
}

internal fun relayEvent(message: String): CloudCaptionEvent {
    require(message.length <= 65_536)
    val json = JSONObject(message)
    return when (json.getString("type")) {
        "ready" -> CloudCaptionEvent.Ready
        "caption" -> CloudCaptionEvent.Caption(json.get("id").toString(), json.getString("original"),
            json.getString("text"), json.getBoolean("final"))
        "balance" -> CloudCaptionEvent.Balance(json.getLong("remainingMs").coerceAtLeast(0))
        "closed" -> CloudCaptionEvent.Closed
        "error" -> CloudCaptionEvent.Error(json.optString("code", "connection"))
        else -> error("Invalid relay event")
    }
}
