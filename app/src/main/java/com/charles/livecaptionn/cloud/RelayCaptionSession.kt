package com.charles.livecaptionn.cloud

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject

internal interface RelaySocket {
    val queuedBytes: Long
    fun sendPcm(bytes: ByteArray, length: Int): Boolean
    fun sendFinish(): Boolean
    fun close()
    fun cancel()
}

internal interface RelaySocketListener {
    fun onMessage(text: String)
    fun onDisconnected(code: String)
}

internal sealed interface RelayConnection {
    data class Connected(val socket: RelaySocket) : RelayConnection
    data class Rejected(val code: String) : RelayConnection
}

internal class RelayCaptionSession(
    private val task: CloudCaptionTask,
    private val connect: (RelaySocketListener) -> RelayConnection,
    private val onEvent: (CloudCaptionEvent) -> Unit,
    private val onTerminated: () -> Unit = {},
    private val readyTimeoutMs: Long = 12_000,
    private val finishTimeoutMs: Long = if (task == CloudCaptionTask.TRANSLATE) 4_000 else 10_000,
) : CloudCaptionSession, RelaySocketListener {
    private enum class State { NEW, CONNECTING, READY, FINISHING, TERMINAL }

    private data class Update(
        val event: CloudCaptionEvent?,
        val socket: RelaySocket? = null,
        val finished: Boolean? = null,
    )

    private val lock = Any()
    private val timerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val completion = CompletableDeferred<Boolean>()
    private var deadline: Job? = null
    private var socket: RelaySocket? = null
    private var state = State.NEW

    override fun start(): Boolean {
        val failed = synchronized(lock) {
            if (state != State.NEW) return false
            state = State.CONNECTING
            val connection = try {
                connect(this)
            } catch (_: RuntimeException) {
                RelayConnection.Rejected("connection")
            }
            when (connection) {
                is RelayConnection.Connected -> {
                    socket = connection.socket
                    armDeadlineLocked(State.CONNECTING, readyTimeoutMs)
                    return true
                }

                is RelayConnection.Rejected -> failLocked(connection.code)
            }
        }
        publish(failed)
        return false
    }

    override fun offerPcm(bytes: ByteArray, length: Int): Boolean {
        if (length !in 2..MAX_PCM_FRAME || length > bytes.size || length % 2 != 0) return false
        val failed = synchronized(lock) {
            if (state != State.READY) return false
            val current = checkNotNull(socket)
            if (current.queuedBytes + length <= MAX_QUEUED_PCM && current.sendPcm(bytes, length)) return true
            failLocked("connection")
        }
        publish(failed)
        return false
    }

    override suspend fun finish(): Boolean {
        val failure = synchronized(lock) {
            when (state) {
                State.NEW, State.CONNECTING -> terminateLocked(event = null, finished = false)
                State.READY -> {
                    state = State.FINISHING
                    if (checkNotNull(socket).sendFinish()) {
                        armDeadlineLocked(State.FINISHING, finishTimeoutMs)
                        null
                    } else {
                        failLocked("connection")
                    }
                }

                State.FINISHING, State.TERMINAL -> null
            }
        }
        failure?.let(::publish)
        return completion.await()
    }

    override fun abort() {
        val aborted = synchronized(lock) {
            if (state == State.TERMINAL) return
            terminateLocked(event = null, finished = false)
        }
        publish(aborted)
    }

    override fun onMessage(text: String) {
        val event = parseRelayEvent(text, task)
        val update = synchronized(lock) {
            if (state == State.NEW || state == State.TERMINAL) return
            when (event) {
                CloudCaptionEvent.Ready -> {
                    if (state != State.CONNECTING) return
                    deadline?.cancel()
                    state = State.READY
                    Update(event)
                }

                is CloudCaptionEvent.Delta, is CloudCaptionEvent.Final -> {
                    if (state == State.CONNECTING) failLocked("upstream") else Update(event)
                }

                CloudCaptionEvent.Closed -> {
                    if (state == State.FINISHING) terminateLocked(event, finished = true)
                    else failLocked("connection")
                }

                is CloudCaptionEvent.Error -> failLocked(event.code)
            }
        }
        publish(update)
    }

    override fun onDisconnected(code: String) {
        val failed = synchronized(lock) {
            if (state == State.NEW || state == State.TERMINAL) return
            failLocked(code)
        }
        publish(failed)
    }

    private fun armDeadlineLocked(expected: State, timeoutMs: Long) {
        deadline?.cancel()
        deadline = timerScope.launch {
            delay(timeoutMs)
            val failed = synchronized(lock) {
                if (state != expected) return@launch
                failLocked("connection")
            }
            publish(failed)
        }
    }

    private fun failLocked(code: String): Update =
        terminateLocked(CloudCaptionEvent.Error(allowlistedRelayError(code)), finished = false)

    private fun terminateLocked(event: CloudCaptionEvent?, finished: Boolean): Update {
        state = State.TERMINAL
        timerScope.cancel()
        return Update(event, socket, finished).also { socket = null }
    }

    // Listener callbacks never run with the state lock held. Consumers fence in-flight
    // callbacks against their own session and pause generation when replacing a session.
    private fun publish(update: Update) {
        val finished = update.finished
        if (finished == null) {
            update.event?.let(onEvent)
            return
        }
        try {
            if (finished) update.socket?.close() else update.socket?.cancel()
            onTerminated()
            update.event?.let(onEvent)
        } finally {
            completion.complete(finished)
        }
    }

    private companion object {
        const val MAX_PCM_FRAME = 6_400
        const val MAX_QUEUED_PCM = 32_000L // 16,000 samples/second at two bytes per sample.
    }
}

private fun parseRelayEvent(text: String, task: CloudCaptionTask): CloudCaptionEvent {
    val malformed = CloudCaptionEvent.Error("upstream")
    if (text.length > 32_768) return malformed
    val event = try {
        JSONObject(text)
    } catch (_: JSONException) {
        return malformed
    }
    return when (event.opt("type")) {
        "ready" -> CloudCaptionEvent.Ready
        "closed" -> CloudCaptionEvent.Closed
        "error" -> CloudCaptionEvent.Error(allowlistedRelayError(event.opt("code") as? String))
        "delta", "final" -> parseCaptionText(event, task) ?: malformed
        else -> malformed
    }
}

private fun parseCaptionText(event: JSONObject, task: CloudCaptionTask): CloudCaptionEvent? {
    val text = event.opt("text") as? String ?: return null
    val id = (event.opt("id") as? String)?.takeIf { it.isNotBlank() && it.length <= 200 }
    val final = event.opt("type") == "final"
    return when (task) {
        CloudCaptionTask.TRANSLATE -> if (final || event.has("id")) null else CloudCaptionEvent.Delta(text, null)
        CloudCaptionTask.TRANSCRIBE -> when {
            id == null -> null
            final -> CloudCaptionEvent.Final(text, id)
            else -> CloudCaptionEvent.Delta(text, id)
        }
    }
}

private fun allowlistedRelayError(code: String?): String = when (code) {
    "auth", "quota", "connection", "config", "upstream" -> code
    else -> "upstream"
}
