package com.charles.livecaptionn.cloud

import java.util.concurrent.TimeUnit
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

internal fun captionHandshakeError(httpCode: Int?): String = when (httpCode ?: 0) {
    401, 403 -> "auth"
    402 -> "balance"
    409 -> "busy"
    429 -> "quota"
    in 500..599 -> "upstream"
    else -> "connection"
}

/** Dedicated one-attempt WebSocket transport; no runtime URL override or logging. */
internal class RelayTransport {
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
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }

    fun connect(ticket: String, listener: WebSocketListener): WebSocket =
        http.newWebSocket(request(ticket), listener)

    internal fun request(ticket: String): Request {
        val origin = com.charles.livecaptionn.BuildConfig.LIVE_SERVICE_URL
        require(origin.startsWith("https://") && ticket.isNotBlank())
        return Request.Builder().url("wss://" + origin.removePrefix("https://") + "/v1/live")
            .header("Authorization", "Bearer $ticket").build()
    }
}
