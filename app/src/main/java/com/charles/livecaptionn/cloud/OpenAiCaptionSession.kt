package com.charles.livecaptionn.cloud

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// After the upgrade, the relay still needs to connect, send settings and receive session.updated.
private const val RELAY_CONFIG_TIMEOUT_MS = 24_000L
// Bound ticket issuance and TLS/WebSocket upgrade independently of provider configuration.
private const val RELAY_SOCKET_TIMEOUT_MS = TICKET_TIMEOUT_MS + 17_000L
internal const val RELAY_STARTUP_TIMEOUT_MS = RELAY_SOCKET_TIMEOUT_MS + RELAY_CONFIG_TIMEOUT_MS

internal interface OpenAiSocket {
    val queuedBytes: Long
    val closeCode: Int? get() = null
    fun send(text: String): Boolean
    fun close()
    fun cancel()
}

internal interface OpenAiSocketListener {
    fun onOpen()
    fun onMessage(text: String)
    fun onDisconnected(code: String)
}

internal sealed interface OpenAiConnection {
    data class Connected(val socket: OpenAiSocket) : OpenAiConnection
    data class Rejected(val code: String) : OpenAiConnection
}

internal class OpenAiCaptionSession(
    task: CloudCaptionTask,
    language: String,
    private val connect: (OpenAiSocketListener) -> OpenAiConnection,
    private val onEvent: (CloudCaptionEvent) -> Unit,
    private val diagnostics: CaptionConnectionDiagnostics? = null,
    private val readyTimeoutMs: Long = RELAY_CONFIG_TIMEOUT_MS,
    private val finishTimeoutMs: Long = 10_000,
    private val maxSessionMs: Long = 30 * 60_000L,
    timerDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : CloudCaptionSession, OpenAiSocketListener {
    private enum class State { NEW, CONNECTING, CONFIGURING, READY, FINISHING, TERMINAL }

    private data class Update(
        val events: List<CloudCaptionEvent>,
        val socket: OpenAiSocket? = null,
        val finished: Boolean? = null,
    )

    private val lock = Any()
    private val protocol = OpenAiRealtimeProtocol(task, language)
    private val timerScope = CoroutineScope(timerDispatcher + SupervisorJob())
    private val completion = CompletableDeferred<Boolean>()
    private var socket: OpenAiSocket? = null
    private var state = State.NEW
    private var shortClose = task == CloudCaptionTask.TRANSLATE
    @Volatile override var failureCode: String? = null
        private set

    override fun start(): Boolean {
        val failure = synchronized(lock) {
            if (state != State.NEW) return false
            diagnostics?.begin()
            state = State.CONNECTING
            val connection = try {
                connect(this)
            } catch (_: RuntimeException) {
                // I/O failures are classified by the asynchronous transport.
                // Invalid local setup must not request another ticket.
                OpenAiConnection.Rejected("config")
            }
            when (connection) {
                is OpenAiConnection.Connected -> {
                    socket = connection.socket
                    armDeadlineLocked(RELAY_SOCKET_TIMEOUT_MS,
                        "connection", State.CONNECTING)
                    return true
                }

                is OpenAiConnection.Rejected -> failLocked(connection.code)
            }
        }
        publish(failure)
        return false
    }

    override fun onOpen() {
        val failure = synchronized(lock) {
            if (state != State.CONNECTING) return
            diagnostics?.opened()
            val code = sendFailureLocked(listOf(protocol.configuration()))
            if (code != null) failLocked(code)
            else {
                state = State.CONFIGURING
                armDeadlineLocked(readyTimeoutMs, "connection", State.CONFIGURING)
                null
            }
        }
        failure?.let(::publish)
    }

    override fun offerPcm(bytes: ByteArray, length: Int): Boolean {
        val update = synchronized(lock) {
            if (state != State.READY) return false
            if (length > 0) shortClose = false
            applyLocked(protocol.offerPcm(bytes, length))
        }
        publish(update)
        return update.finished == null
    }

    override suspend fun finish(): Boolean {
        val update = synchronized(lock) {
            when (state) {
                State.NEW, State.CONNECTING, State.CONFIGURING -> terminateLocked(emptyList(), finished = false)
                State.READY -> {
                    state = State.FINISHING
                    applyLocked(protocol.finishInput()).also {
                        if (state == State.FINISHING) {
                            // A translation can still emit text before session.closed. Capture has
                            // already stopped. Keep the shorter deadline for an empty translation.
                            val waitMs = if (shortClose) minOf(4_000L, finishTimeoutMs) else finishTimeoutMs
                            armDeadlineLocked(waitMs, "connection", State.FINISHING)
                        }
                    }
                }

                State.FINISHING, State.TERMINAL -> null
            }
        }
        update?.let(::publish)
        return completion.await()
    }

    override fun abort() {
        val update = synchronized(lock) {
            if (state == State.TERMINAL) return
            terminateLocked(emptyList(), finished = false)
        }
        publish(update)
    }

    override fun onMessage(text: String) {
        val update = synchronized(lock) {
            if (state == State.NEW || state == State.CONNECTING || state == State.TERMINAL) return
            diagnostics?.received()
            applyLocked(protocol.receive(text))
        }
        publish(update)
    }

    override fun onDisconnected(code: String) {
        val update = synchronized(lock) {
            if (state == State.NEW || state == State.TERMINAL) return
            failLocked(code)
        }
        publish(update)
    }

    private fun applyLocked(update: OpenAiProtocolUpdate): Update {
        sendFailureLocked(update.outbound)?.let { return failLocked(it) }
        val events = mutableListOf<CloudCaptionEvent>()
        for (event in update.events) {
            when (event) {
                CloudCaptionEvent.Ready -> if (state == State.CONFIGURING) {
                    state = State.READY
                    diagnostics?.ready()
                    // This local rotation is not a provider quota. Never interrupt a final drain.
                    armDeadlineLocked(maxSessionMs, "renew", State.READY)
                    events += event
                }

                is CloudCaptionEvent.Committed, is CloudCaptionEvent.Delta, is CloudCaptionEvent.Final -> {
                    if ((event is CloudCaptionEvent.Delta && event.text.isNotBlank()) ||
                        (event is CloudCaptionEvent.Final && event.text.isNotBlank())) {
                        diagnostics?.translationReceived()
                    }
                    if (state == State.READY || state == State.FINISHING) events += event
                }

                CloudCaptionEvent.Closed -> return if (state == State.FINISHING) {
                    terminateLocked(events + event, finished = true)
                } else failLocked("connection")

                is CloudCaptionEvent.Error -> return terminateLocked(events + stableError(event.code), finished = false)
            }
        }
        return Update(events)
    }

    private fun sendFailureLocked(messages: List<String>): String? {
        if (messages.isEmpty()) return null
        val current = socket ?: return "connection"
        // After configuration only fixed ASCII commands and standard Base64 leave the protocol.
        val outgoingBytes = messages.sumOf {
            if (state == State.CONNECTING) it.encodeToByteArray().size.toLong() else it.length.toLong()
        }
        val queuedBytes = current.queuedBytes
        if (queuedBytes > MAX_QUEUED_BYTES - outgoingBytes) return "backpressure"
        if (!messages.all(current::send)) return "connection"
        diagnostics?.sent(queuedBytes)
        return null
    }

    private fun armDeadlineLocked(timeoutMs: Long, code: String, vararg activeStates: State) {
        timerScope.launch {
            delay(timeoutMs)
            val failed = synchronized(lock) {
                if (state !in activeStates) return@launch
                failLocked(code)
            }
            publish(failed)
        }
    }

    private fun failLocked(code: String) = terminateLocked(listOf(stableError(code)), finished = false)

    private fun stableError(code: String) = CloudCaptionEvent.Error(when (code) {
        "auth", "config", "connection", "quota", "busy", "upstream", "backpressure", "server", "renew",
        "no_caption", "audio_wait", "time_exhausted" -> code
        else -> "upstream"
    })

    private fun terminateLocked(events: List<CloudCaptionEvent>, finished: Boolean): Update {
        // Record the cause before releasing the lock. Capture can observe offerPcm(false)
        // before the separate WebSocket callback has reached its owner.
        failureCode = (events.lastOrNull() as? CloudCaptionEvent.Error)?.code
        failureCode?.let { diagnostics?.fail(it, socket) }
        diagnostics?.end()
        state = State.TERMINAL
        timerScope.cancel()
        return Update(events, socket, finished).also { socket = null }
    }

    // Do not hold the transport lock while calling the owning capture engine. The owner
    // ignores callbacks that were in flight when it invalidated its session on pause or stop.
    private fun publish(update: Update) {
        val finished = update.finished
        if (finished == null) {
            update.events.forEach(onEvent)
            return
        }
        try {
            if (finished) update.socket?.close() else update.socket?.cancel()
            update.events.forEach(onEvent)
        } finally {
            completion.complete(finished)
        }
    }

    private companion object {
        // 24 kHz PCM16 expands to 64,000 base64 bytes per second before JSON overhead.
        const val MAX_QUEUED_BYTES = 64_000L
    }
}
