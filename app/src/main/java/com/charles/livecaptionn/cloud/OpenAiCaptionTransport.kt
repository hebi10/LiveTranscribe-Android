package com.charles.livecaptionn.cloud

import com.charles.livecaptionn.comic.COMIC_MAX_RETRY_MS
import com.charles.livecaptionn.comic.ComicAuthBlocked
import com.charles.livecaptionn.comic.ComicRateLimited
import com.charles.livecaptionn.comic.ComicQuotaExceeded
import com.charles.livecaptionn.comic.ComicUsageConflict
import com.charles.livecaptionn.comic.comicRequest
import com.charles.livecaptionn.comic.readComicReply
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Callback
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

internal const val TICKET_TIMEOUT_MS = 26_000L

internal fun captionHandshakeError(
    httpCode: Int?, retryAfter: Boolean = false, recovery: String? = null
): String = when (httpCode) {
    null, 408 -> "connection"
    401, 403 -> "auth"
    409 -> "busy"
    402 -> "time_exhausted"
    429 -> if (recovery == "audio_wait") "audio_wait" else "quota"
    in 500..599 -> if (retryAfter) "quota" else "server"
    else -> "config"
}

internal fun canRetryComic(action: String?, retryAfter: String?): Boolean =
    action == "page_busy" && retryAfter == null

internal fun comicRetryDelay(header: String?, now: Long): Long {
    val value = header?.trim() ?: return 0L
    if (value.isNotEmpty() && value.all { it in '0'..'9' }) {
        return (value.toLongOrNull() ?: Long.MAX_VALUE).coerceAtMost(COMIC_MAX_RETRY_MS / 1_000) * 1_000
    }
    return try {
        val date = java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        (date.toInstant().toEpochMilli() - now).coerceIn(0L, COMIC_MAX_RETRY_MS)
    } catch (_: java.time.DateTimeException) {
        0L
    } catch (_: ArithmeticException) {
        0L
    }
}

internal fun comicHttpFailure(code: Int, recovery: String?, retryAfter: String?): IOException = when {
    code == 401 || code == 403 || code == 424 -> ComicAuthBlocked()
    code == 402 || (code == 429 && recovery == "image_limit") -> ComicQuotaExceeded()
    code == 409 -> ComicUsageConflict()
    code == 429 || (code in 500..599 && retryAfter != null) -> ComicRateLimited(
        code == 429 && canRetryComic(recovery, retryAfter),
        comicRetryDelay(retryAfter, System.currentTimeMillis())
    )
    else -> IOException(captionHandshakeError(code))
}

/** Only a fresh relay ticket can open the WebSocket on the configured origin. */
internal class OpenAiCaptionTransport(
    private val origin: String,
    private val metered: Boolean,
) {
    init { require(isRelayOrigin(origin)) }

    suspend fun translateComic(
        source: String, texts: List<String>, installation: String, usage: ComicUsage?,
    ): List<String> {
        val request = comicPageRequest(source, texts, installation, usage)
        val translated = executeComic(request) { readComicReply(it, texts.size) }
        if (metered && usage?.account?.valid != true) throw ComicAuthBlocked()
        return translated
    }

    internal suspend fun comicPageRequest(
        source: String, texts: List<String>, installation: String, usage: ComicUsage? = null,
    ): Request {
        val body = comicRequest(source, texts, installation)
        return Request.Builder().url("$origin/v1/free/comic")
            .header("Cache-Control", "no-store")
            .apply {
                if (metered) {
                    if (usage == null) throw ComicAuthBlocked()
                    header("Authorization", usage.account.bearer())
                    header("X-Usage-Kind", usage.kind.name.lowercase())
                    header("X-Usage-Id", usage.id)
                }
            }
            .post(body.toRequestBody("application/json".toMediaType())).build()
    }

    fun connect(
        task: CloudCaptionTask, language: String, installation: String, listener: OpenAiSocketListener,
        account: TranslationAccount?,
    ): OpenAiSocket = PendingSocket(listener).apply {
        start {
            when (val result = postTicket(ticketRequest(ticketPayload(task, language, installation), account))) {
                is TicketResult.Granted -> {
                    if (metered && account?.valid != true) throw ComicAuthBlocked()
                    streamRequest(result.ticket, installation)
                }
                is TicketResult.Failed -> {
                    fail(result.code)
                    null
                }
            }
        }
    }

    internal suspend fun ticketRequest(body: ByteArray, account: TranslationAccount? = null): Request =
        Request.Builder().url("$origin/v1/free/ticket")
            .apply {
                if (metered) header("Authorization", account?.bearer() ?: throw ComicAuthBlocked())
            }
            .header("Cache-Control", "no-store")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()

    internal fun streamRequest(ticket: String, installation: String): Request {
        require(RELAY_TICKET.matches(ticket))
        return Request.Builder().url("$origin/v1/free/stream")
            .header("Authorization", "Bearer $ticket")
            .header("X-Installation-Id", installation)
            .build()
    }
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

    private val ticketHttp by lazy {
        http.newBuilder().readTimeout(18, TimeUnit.SECONDS)
            .callTimeout(TICKET_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
    }

    private val comicHttp by lazy {
        http.newBuilder().readTimeout(30, TimeUnit.SECONDS).callTimeout(38, TimeUnit.SECONDS).build()
    }

    private suspend fun executeComic(request: Request, parse: (String) -> List<String>?): List<String> {
        currentCoroutineContext().ensureActive()
        return suspendCancellableCoroutine { result ->
            val call = comicHttp.newCall(request)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    result.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val lines = response.use {
                            if (!it.isSuccessful) throw comicHttpFailure(
                                it.code, it.header("X-Relay-Recovery"), it.header("Retry-After")
                            )
                            val stream = it.body.source()
                            if (stream.request(32769)) throw IOException("oversize")
                            parse(stream.readUtf8()) ?: throw IOException("invalid")
                        }
                        result.resume(lines)
                    } catch (failure: Exception) {
                        result.resumeWithException(failure)
                    }
                }
            })
        }
    }

    private inner class PendingSocket(
        private val listener: OpenAiSocketListener,
    ) : OpenAiSocket, WebSocketListener() {
        private val scope = CoroutineScope(Dispatchers.IO)
        private val lock = Any()
        @Volatile override var closeCode: Int? = null
            private set
        private var stopped = false
        private var issuing: Call? = null
        private var socket: WebSocket? = null

        override val queuedBytes: Long get() = synchronized(lock) { socket?.queueSize() ?: 0L }
        override fun send(text: String) = synchronized(lock) { !stopped && socket?.send(text) == true }
        override fun close() = stop(graceful = true)
        override fun cancel() = stop(graceful = false)

        fun postTicket(request: Request): TicketResult {
            val call = ticketHttp.newCall(request)
            synchronized(lock) {
                if (stopped) throw CancellationException()
                issuing = call
            }
            return try {
                call.execute().use { response ->
                    if (response.code != 200) return TicketResult.Failed(
                        captionHandshakeError(response.code, response.header("Retry-After") != null,
                            response.header("X-Relay-Recovery"))
                    )
                    val source = response.body.source()
                    if (source.request(2049L)) return TicketResult.Failed("config")
                    val ticket = readRelayTicket(source.readUtf8()) ?: return TicketResult.Failed("config")
                    TicketResult.Granted(ticket)
                }
            } finally {
                synchronized(lock) { issuing = null }
            }
        }

        fun start(prepare: suspend () -> Request?) {
            scope.launch {
                try {
                    val request = prepare() ?: return@launch
                    synchronized(lock) {
                        if (!stopped) socket = http.newWebSocket(request, this@PendingSocket)
                    }
                } catch (_: ComicAuthBlocked) {
                    fail("auth")
                } catch (_: CancellationException) {
                    fail("auth")
                } catch (_: IOException) {
                    fail("connection")
                } catch (_: RuntimeException) {
                    fail("config")
                }
            }
        }

        private fun stop(graceful: Boolean) {
            val active = synchronized(lock) {
                if (stopped) return
                stopped = true
                issuing?.cancel()
                issuing = null
                socket.also { socket = null }
            }
            scope.cancel()
            if (graceful) active?.close(1000, null) else active?.cancel()
        }

        // Never call the session while holding our lock. Its termination path cancels this socket.
        fun fail(code: String) {
            if (!synchronized(lock) { stopped }) listener.onDisconnected(code)
        }

        private fun active(ws: WebSocket) = synchronized(lock) { !stopped && socket === ws }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (active(webSocket)) listener.onOpen()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (active(webSocket)) listener.onMessage(text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = fail("upstream")

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            closeCode = code
            fail(when (code) {
                1008, 4401, 4403 -> "auth"
                1002, 1003, 1007, 1009 -> "config"
                1013, 4429 -> "quota"
                else -> "connection"
            })
            webSocket.close(1000, null)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val code = captionHandshakeError(response?.code, response?.header("Retry-After") != null)
            response?.body?.close()
            fail(code)
        }
    }
}
