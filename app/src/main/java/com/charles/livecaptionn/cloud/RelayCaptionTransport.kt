package com.charles.livecaptionn.cloud

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONException
import org.json.JSONObject

internal val RELAY_PAIRING_CODE = Regex("[A-Za-z0-9_-]{16}")
internal val RELAY_PAIRING_TOKEN = Regex("[A-Za-z0-9_-]{43}")
internal val RELAY_CAPTURE_LANGUAGES = setOf("auto", "en", "ja")

internal sealed interface RelayPairResponse {
    class Paired(val token: String) : RelayPairResponse
    data object Rejected : RelayPairResponse
    data object Unavailable : RelayPairResponse
}

/** The only runtime transport for pairing and captions. The build fixes its HTTPS origin. */
internal class RelayCaptionTransport private constructor(private val origin: HttpUrl) {
    val originId: String get() = origin.toString()

    private val http by lazy {
        OkHttpClient.Builder()
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .webSocketCloseTimeout(2, TimeUnit.SECONDS)
            .build()
    }

    fun pair(code: String): RelayPairResponse = try {
        val request = pairingRequest(code)
        http.newCall(request).apply { timeout().timeout(10, TimeUnit.SECONDS) }.execute().use { response ->
            when (response.code) {
                200 -> {
                    val payload = response.peekBody(1_025).string()
                    val token = (JSONObject(payload).opt("token") as? String)
                        ?.takeIf(RELAY_PAIRING_TOKEN::matches)
                    if (payload.length <= 1_024 && token != null) RelayPairResponse.Paired(token)
                    else RelayPairResponse.Unavailable
                }

                401, 403 -> RelayPairResponse.Rejected
                else -> RelayPairResponse.Unavailable
            }
        }
    } catch (_: IOException) {
        RelayPairResponse.Unavailable
    } catch (_: JSONException) {
        RelayPairResponse.Unavailable
    }

    /** An unknown/expired token is already unusable and can be retired locally. */
    fun revoke(token: String): Boolean = try {
        http.newCall(revocationRequest(token)).apply { timeout().timeout(10, TimeUnit.SECONDS) }
            .execute().use { it.code == 204 || it.code == 401 }
    } catch (_: IOException) {
        false
    }

    fun connect(task: CloudCaptionTask, language: String, token: String, listener: RelaySocketListener): RelaySocket {
        val socket = http.newWebSocket(streamingRequest(task, language, token), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) = listener.onMessage(text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                listener.onDisconnected("upstream")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                listener.onDisconnected("connection")
                webSocket.close(1000, null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = when (response?.code) {
                    401, 403 -> "auth"
                    429 -> "quota"
                    else -> "connection"
                }
                response?.body?.close()
                listener.onDisconnected(code)
            }
        })
        return object : RelaySocket {
            override val queuedBytes: Long get() = socket.queueSize()

            override fun sendPcm(bytes: ByteArray, length: Int): Boolean =
                socket.send(bytes.toByteString(offset = 0, byteCount = length))

            override fun sendFinish(): Boolean = socket.send("""{"type":"finish"}""")

            override fun close() {
                socket.close(1000, null)
            }

            override fun cancel() = socket.cancel()
        }
    }

    internal fun pairingRequest(code: String): Request {
        require(RELAY_PAIRING_CODE.matches(code))
        return Request.Builder()
            .url(pairingUrl())
            .post(JSONObject().put("code", code).toString().toRequestBody(JSON))
            .build()
    }

    internal fun revocationRequest(token: String): Request = authenticatedRequest(token)
        .url(pairingUrl())
        .delete()
        .build()

    internal fun streamingRequest(task: CloudCaptionTask, language: String, token: String): Request {
        require(language in RELAY_CAPTURE_LANGUAGES)
        val httpsUrl = origin.newBuilder().addPathSegments("v1/stream")
            .addQueryParameter("task", task.wireName)
            .addQueryParameter("language", language)
            .build().toString()
        // OkHttp normalizes wss:// to HTTPS internally for its TLS WebSocket upgrade.
        return authenticatedRequest(token).url(httpsUrl.replaceFirst("https://", "wss://")).build()
    }

    private fun pairingUrl() = origin.newBuilder().addPathSegments("v1/pair").build()

    private fun authenticatedRequest(token: String): Request.Builder {
        require(RELAY_PAIRING_TOKEN.matches(token))
        return Request.Builder().header("Authorization", "Bearer $token")
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        fun create(configuredOrigin: String): RelayCaptionTransport? {
            if (!configuredOrigin.startsWith("https://")) return null
            val authority = configuredOrigin.removePrefix("https://").removeSuffix("/")
            if (authority.isEmpty() || authority.any { it.isWhitespace() || it.isISOControl() || it in "/\\@?#%" }) {
                return null
            }
            val origin = configuredOrigin.toHttpUrlOrNull() ?: return null
            return RelayCaptionTransport(origin)
        }
    }
}
