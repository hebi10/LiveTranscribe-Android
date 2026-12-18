package com.charles.livecaptionn.speech

import com.charles.livecaptionn.cloud.CloudCaptionEvent
import com.charles.livecaptionn.cloud.CloudCaptionSession
import com.charles.livecaptionn.cloud.CloudCaptionTask
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal class CloudSpeechPipeline(
    private val createSession: (CloudCaptionTask, String, (CloudCaptionEvent) -> Unit) -> CloudCaptionSession,
    private val task: CloudCaptionTask,
    private val language: String,
    private val nextId: () -> Long,
    private val publish: (Long, String, Boolean) -> Unit,
    private val discardDrafts: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val onCaption: ((Long, CloudCaptionEvent.Caption) -> Unit)? = null,
    private val onBalance: (Long) -> Unit = {},
    private val onSilence: (() -> Unit)? = null
) {
    private class Connection(val buffer: CloudCaptionBuffer) {
        val lineIds = LinkedHashMap<String, Long>()
        val finals = LinkedHashSet<String>()
        val readiness = CompletableDeferred<Boolean>()
        lateinit var session: CloudCaptionSession
        var ready = false
        var closed = false
    }

    private val lock = Any()
    private var current: Connection? = null
    private var inputEnabled = true
    private var ended = false
    private var drainFailed = false
    private var releaseRetries = 0
    private var retryDelayMs = 0L

    val isReady: Boolean get() = synchronized(lock) {
        inputEnabled && current?.ready == true
    }

    suspend fun awaitReady(): Boolean {
        val delayMs = synchronized(lock) { retryDelayMs.also { retryDelayMs = 0 } }
        if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
        val connection = synchronized(lock) {
            if (!inputEnabled || ended) return false
            current ?: startConnection()
        }
        val ready = withTimeoutOrNull(READY_TIMEOUT_MS) { connection.readiness.await() }
        if (ready == null) fail(connection, "connection")
        return ready == true && synchronized(lock) {
            current === connection && inputEnabled
        }
    }

    private fun startConnection(): Connection {
        val connection = Connection(CloudCaptionBuffer(task, nextId, publish))
        connection.session = createSession(task, language) { event -> receive(connection, event) }
        current = connection
        if (!connection.session.start()) fail(connection, "auth")
        return connection
    }

    fun offerPcm(audio: ByteArray, length: Int): Boolean = synchronized(lock) {
        val connection = current ?: return@synchronized false
        if (!inputEnabled || !connection.ready) return@synchronized false
        if (connection.session.offerPcm(audio, length)) return@synchronized true
        fail(connection, "connection")
        false
    }

    fun pause() = synchronized(lock) {
        inputEnabled = false
        detach()
        discardDrafts()
    }

    fun resume() = synchronized(lock) {
        if (!ended && !inputEnabled) {
            // A cancelled socket may still have an unsettled hold on the server.
            releaseRetries = 2
            inputEnabled = true
        }
    }

    fun endInput() = synchronized(lock) {
        inputEnabled = false
        ended = true
    }

    fun abort() = synchronized(lock) {
        endInput()
        detach()
        discardDrafts()
    }

    suspend fun finish(): Boolean {
        endInput()
        val connection = synchronized(lock) {
            val active = current
            if (active == null || !active.ready) {
                detach()
                discardDrafts()
                return !drainFailed
            }
            active
        }
        val drained = connection.session.finish()
        return synchronized(lock) {
            val success = drained && current === connection && !drainFailed
            if (success && !connection.closed) connection.buffer.finish()
            if (current === connection) detach()
            discardDrafts()
            success
        }
    }

    private fun receive(connection: Connection, event: CloudCaptionEvent): Unit = synchronized(lock) {
        if (current !== connection || connection.closed) return@synchronized
        when (event) {
            CloudCaptionEvent.Ready -> {
                if (!inputEnabled) return@synchronized
                releaseRetries = 0
                connection.ready = true
                connection.readiness.complete(true)
            }
            is CloudCaptionEvent.Balance -> if (connection.ready) onBalance(event.remainingMs)
            is CloudCaptionEvent.Caption -> if (connection.ready && event.id !in connection.finals) {
                val id = connection.lineIds.getOrPut(event.id, nextId)
                if (event.final) {
                    connection.lineIds.remove(event.id)
                    connection.finals.add(event.id)
                    if (connection.finals.size > 128) connection.finals.remove(connection.finals.first())
                }
                if (connection.lineIds.size > 32) fail(connection, "upstream")
                else if (onCaption != null) onCaption.invoke(id, event)
                else publish(id, event.text.ifBlank { event.original }, event.final)
            }
            is CloudCaptionEvent.Delta -> if (connection.ready) connection.buffer.delta(event)
            is CloudCaptionEvent.Final -> if (connection.ready) connection.buffer.final(event)
            CloudCaptionEvent.Closed -> {
                if (inputEnabled) {
                    fail(connection, "connection")
                } else {
                    connection.buffer.finish()
                    connection.closed = true
                    connection.readiness.complete(false)
                }
            }
            is CloudCaptionEvent.Error -> if (event.code == "silence" && inputEnabled && onSilence != null) {
                pause()
                onSilence.invoke()
            } else if (event.code == "busy" && inputEnabled && !connection.ready && releaseRetries > 0) {
                retryDelayMs = if (releaseRetries == 2) 450L else 1_400L
                releaseRetries--
                detach()
            } else fail(connection, event.code)
        }
        Unit
    }

    private fun fail(connection: Connection, code: String) = synchronized(lock) {
        if (current !== connection) return@synchronized
        val report = inputEnabled
        // The transport can fail between closing input and awaiting the last caption.
        // Preserve that failure for finish() without issuing a second stop callback.
        drainFailed = code != "balance" || !connection.ready
        endInput()
        detach()
        discardDrafts()
        if (report) onFailure(cloudErrorMessage(code))
    }

    private fun detach() {
        val connection = current ?: return
        current = null
        connection.readiness.complete(false)
        if (!connection.closed) connection.session.abort()
    }

    private companion object {
        // This includes Play Integrity warm-up (55 s), ticket HTTP (6 + 40 s) and socket setup.
        // A pause or stop still detaches immediately. Only a ready session receives audio.
        const val READY_TIMEOUT_MS = 125_000L
    }
}

internal fun cloudErrorMessage(code: String): String = when (code) {
    "auth" -> "로그인과 이용 시간을 확인한 뒤 다시 시작해 주세요. (OA-01)"
    "quota" -> "서버 요청이 많습니다. 잠시 뒤 다시 시도해 주세요. (OA-02)"
    "config" -> "온라인 자막을 준비하고 있습니다. 잠시 뒤 다시 시도해 주세요. (OA-03)"
    "upstream" -> "음성 처리에 실패했습니다. 잠시 뒤 다시 시도해 주세요. (OA-04)"
    "balance" -> "이용 시간을 모두 사용했습니다. 홈에서 충전해 주세요."
    "busy" -> "다른 기기에서 사용 중입니다. 기존 자막을 종료해 주세요."
    else -> "연결이 끊겼습니다. 네트워크를 확인하고 다시 시작해 주세요. (OA-05)"
}
