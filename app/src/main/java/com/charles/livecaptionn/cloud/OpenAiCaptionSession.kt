package com.charles.livecaptionn.cloud

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** No audio is buffered across reconnects. Never invoke the capture owner under a socket lock. */
internal class RelaySession(
    private val task: CloudCaptionTask,
    private val language: String,
    private val ticket: suspend () -> String?,
    private val transport: RelayTransport,
    private val publish: (CloudCaptionEvent) -> Unit,
) : CloudCaptionSession, WebSocketListener() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean()
    private val done = AtomicBoolean()
    private val completion = CompletableDeferred<Boolean>()
    @Volatile private var wire: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var finishing = false
    private var sequence = 0

    override fun start(): Boolean {
        if (!started.compareAndSet(false, true) || language !in setOf("auto", "en", "ja")) return false
        scope.launch {
            try {
                val token = ticket()
                if (done.get()) return@launch
                if (token == null) return@launch terminate(CloudCaptionEvent.Error("auth"))
                val opened = transport.connect(token, this@RelaySession)
                wire = opened
                if (done.get()) opened.cancel()
            } catch (failure: com.charles.livecaptionn.account.WalletFailure) {
                terminate(CloudCaptionEvent.Error(captionHandshakeError(failure.code)))
            } catch (_: Exception) {
                terminate(CloudCaptionEvent.Error("connection"))
            }
        }
        return true
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        wire = webSocket
        if (done.get()) return webSocket.cancel()
        val start = JSONObject().put("type", "start").put("task", task.name.lowercase())
            .put("language", language)
        if (!webSocket.send(start.toString())) terminate(CloudCaptionEvent.Error("connection"))
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        if (done.get()) return
        val event = try { relayEvent(text) } catch (_: Exception) {
            return terminate(CloudCaptionEvent.Error("connection"))
        }
        when (event) {
            is CloudCaptionEvent.Error, CloudCaptionEvent.Closed -> terminate(event)
            CloudCaptionEvent.Ready -> {
                ready = true
                publish(event)
                val ms = JSONObject(text).optLong("remainingMs", -1)
                if (ms >= 0) publish(CloudCaptionEvent.Balance(ms))
            }
            else -> if (ready) publish(event)
        }
    }

    override fun offerPcm(bytes: ByteArray, length: Int): Boolean {
        val socket = wire ?: return false
        if (!ready || finishing || done.get() || socket.queueSize() > 32_000L) return false
        val frame = relayFrame(sequence, bytes, length) ?: return false
        sequence++
        return socket.send(frame.toByteString())
    }

    override suspend fun finish(): Boolean {
        finishing = true
        if (!ready) {
            abort()
            return true
        }
        if (!done.get() && wire?.send("""{"type":"finish"}""") != true) abort()
        return withTimeoutOrNull(12_000) { completion.await() } ?: run { abort(); false }
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
        terminate(CloudCaptionEvent.Error(captionHandshakeError(response?.code)))

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) =
        terminate(CloudCaptionEvent.Error("connection"))

    override fun abort() = terminate(null)

    private fun terminate(event: CloudCaptionEvent?) {
        if (!done.compareAndSet(false, true)) return
        val drained = event == CloudCaptionEvent.Closed && finishing
        if (drained) wire?.close(1000, null) else wire?.cancel()
        scope.cancel()
        try {
            if (event != null) publish(event)
        } finally {
            completion.complete(drained)
        }
    }
}
