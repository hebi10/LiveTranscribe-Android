package com.charles.livecaptionn.cloud

import java.util.concurrent.TimeUnit
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

internal fun captionHandshakeError(httpCode: Int?): String = when (httpCode ?: 0) {
    401, 403 -> "auth"
    402, 429 -> "quota"
    in 500..599 -> "upstream"
    else -> "connection"
}

/** Dedicated one-attempt WebSocket transport; no runtime URL override or logging. */
internal class OpenAiCaptionTransport {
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

    fun connect(task: CloudCaptionTask, key: String, safetyId: String, listener: OpenAiSocketListener): OpenAiSocket {
        val socket = http.newWebSocket(request(task, key, safetyId), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = listener.onOpen()

            override fun onMessage(webSocket: WebSocket, text: String) = listener.onMessage(text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                listener.onDisconnected("upstream")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                listener.onDisconnected("connection")
                webSocket.close(1000, null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = captionHandshakeError(response?.code)
                response?.body?.close()
                listener.onDisconnected(code)
            }
        })
        return object : OpenAiSocket {
            override val queuedBytes: Long get() = socket.queueSize()
            override fun send(text: String): Boolean = socket.send(text)
            override fun close() { socket.close(1000, null) }
            override fun cancel() = socket.cancel()
        }
    }

    internal fun request(task: CloudCaptionTask, key: String, safetyId: String): Request {
        require(OPENAI_KEY_FORMAT.matches(key))
        require(OPENAI_INSTALLATION_ID_FORMAT.matches(safetyId))
        val url = when (task) {
            CloudCaptionTask.TRANSLATE -> "wss://api.openai.com/v1/realtime/translations?model=gpt-realtime-translate"
            CloudCaptionTask.TRANSCRIBE -> "wss://api.openai.com/v1/realtime?intent=transcription"
        }
        return Request.Builder().url(url)
            .header("Authorization", "Bearer $key")
            .header("OpenAI-Safety-Identifier", safetyId)
            .build()
    }
}
