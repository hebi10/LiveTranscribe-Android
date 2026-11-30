package com.charles.livecaptionn.cloud

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal interface OpenAiSocket {
    val queuedBytes: Long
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
    private val onTerminated: () -> Unit = {},
    private val readyTimeoutMs: Long = 12_000,
    private val finishTimeoutMs: Long = if (task == CloudCaptionTask.TRANSLATE) 4_000 else 10_000,
    private val maxSessionMs: Long = 30 * 60_000L,
) : CloudCaptionSession, OpenAiSocketListener {
    private enum class State { NEW, CONNECTING, READY, FINISHING, TERMINAL }

    private data class Update(
        val events: List<CloudCaptionEvent>,
        val socket: OpenAiSocket? = null,
        val finished: Boolean? = null,
    )

    private val lock = Any()
    private val protocol = OpenAiRealtimeProtocol(task, language)
    private val timerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val completion = CompletableDeferred<Boolean>()
    private var socket: OpenAiSocket? = null
    private var state = State.NEW
    private var configurationSent = false

    override fun start(): Boolean {
        val failure = synchronized(lock) {
            if (state != State.NEW) return false
            state = State.CONNECTING
            val connection = try {
                connect(this)
            } catch (_: RuntimeException) {
                OpenAiConnection.Rejected("connection")
            }
            when (connection) {
                is OpenAiConnection.Connected -> {
                    socket = connection.socket
                    armDeadlineLocked(readyTimeoutMs, "connection", State.CONNECTING)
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
            if (state != State.CONNECTING || configurationSent) return
            if (!sendLocked(listOf(protocol.configuration()))) failLocked("connection")
            else {
                configurationSent = true
                null
            }
        }
        failure?.let(::publish)
    }

    override fun offerPcm(bytes: ByteArray, length: Int): Boolean {
        if (length !in 2..MAX_PCM_FRAME || length > bytes.size || length % 2 != 0) return false
        val update = synchronized(lock) {
            if (state != State.READY) return false
            applyLocked(protocol.offerPcm(bytes, length))
        }
        publish(update)
        return update.finished == null
    }

    override suspend fun finish(): Boolean {
        val update = synchronized(lock) {
            when (state) {
                State.NEW, State.CONNECTING -> terminateLocked(emptyList(), finished = false)
                State.READY -> {
                    state = State.FINISHING
                    applyLocked(protocol.finishInput()).also {
                        if (state == State.FINISHING) {
                            armDeadlineLocked(finishTimeoutMs, "connection", State.FINISHING)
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
            if (state == State.TERMINAL || !configurationSent) return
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
        if (!sendLocked(update.outbound)) return failLocked("connection")
        val events = mutableListOf<CloudCaptionEvent>()
        for (event in update.events) {
            when (event) {
                CloudCaptionEvent.Ready -> if (state == State.CONNECTING) {
                    state = State.READY
                    armDeadlineLocked(maxSessionMs, "quota", State.READY, State.FINISHING)
                    events += event
                }

                is CloudCaptionEvent.Delta, is CloudCaptionEvent.Final -> {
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

    private fun sendLocked(messages: List<String>): Boolean {
        if (messages.isEmpty()) return true
        val current = socket ?: return false
        val outgoingBytes = messages.sumOf { it.encodeToByteArray().size.toLong() }
        return current.queuedBytes + outgoingBytes <= MAX_QUEUED_BYTES && messages.all(current::send)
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
        "auth", "config", "connection", "quota", "upstream" -> code
        else -> "upstream"
    })

    private fun terminateLocked(events: List<CloudCaptionEvent>, finished: Boolean): Update {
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
            onTerminated()
            update.events.forEach(onEvent)
        } finally {
            completion.complete(finished)
        }
    }

    private companion object {
        const val MAX_PCM_FRAME = 6_400
        // 24 kHz PCM16 expands to 64,000 base64 bytes per second before JSON overhead.
        const val MAX_QUEUED_BYTES = 64_000L
    }
}
