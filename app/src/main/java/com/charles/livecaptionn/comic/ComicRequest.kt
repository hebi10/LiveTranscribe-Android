package com.charles.livecaptionn.comic

import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal const val COMIC_REQUEST_ITEMS = 12
internal const val COMIC_LINE_CHARS = 180
internal const val COMIC_REQUEST_CHARS = 1200
internal const val COMIC_MAX_RETRY_MS = 30 * 60_000L

internal class ComicAuthBlocked : java.io.IOException()

internal val comicLanguages = linkedMapOf("ja" to "일본어", "en" to "영어", "zh" to "중국어")

internal fun validComicLine(value: String, limit: Int) = value.isNotBlank() && value.length <= limit &&
    value.none { it.isISOControl() && it !in "\n\r\t" }

internal fun validateComicInput(source: String, texts: List<String>) {
    require(source in comicLanguages && texts.size in 1..COMIC_REQUEST_ITEMS)
    require(texts.all { validComicLine(it, COMIC_LINE_CHARS) } && texts.sumOf { it.length } <= COMIC_REQUEST_CHARS)
}

internal fun comicRequest(
    source: String, texts: List<String>, installation: String,
    nonce: String = UUID.randomUUID().toString()
): ByteArray {
    validateComicInput(source, texts)
    for (id in listOf(installation, nonce)) {
        val uuid = UUID.fromString(id)
        require(uuid.toString() == id && uuid.version() == 4 && uuid.variant() == 2)
    }
    return JSONObject().put("installation", installation).put("nonce", nonce)
        .put("source", source).put("texts", JSONArray(texts)).toString().encodeToByteArray()
        .also { require(it.size <= 8192) }
}

internal fun comicHash(body: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("livetranscribe-free-v1\nPOST\n/v1/free/comic\n".encodeToByteArray())
    return digest.digest(body).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

internal fun readComicReply(body: String, expected: Int): List<String>? {
    if (expected !in 1..COMIC_REQUEST_ITEMS || body.length > 32768) return null
    return try {
        val obj = JSONObject(body)
        if (obj.length() != 1) return null
        val lines = obj.getJSONArray("translations")
        if (lines.length() != expected) return null
        List(expected) { i ->
            val line = lines.get(i) as? String ?: return null
            if (!validComicLine(line, 360)) return null
            line.trim()
        }
    } catch (_: JSONException) {
        null
    }
}
