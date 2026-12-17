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
    private val onFailure: (String) -> Unit
) {
    private class Connection(val buffer: CloudCaptionBuffer) {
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

    val isReady: Boolean get() = synchronized(lock) {
        inputEnabled && current?.ready == true
    }

    suspend fun awaitReady(): Boolean {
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
        if (!ended) inputEnabled = true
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
                connection.ready = true
                connection.readiness.complete(true)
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
            is CloudCaptionEvent.Error -> fail(connection, event.code)
        }
        Unit
    }

    private fun fail(connection: Connection, code: String) = synchronized(lock) {
        if (current !== connection) return@synchronized
        val report = inputEnabled
        // The transport can fail between closing input and awaiting the last caption.
        // Preserve that failure for finish() without issuing a second stop callback.
        drainFailed = true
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
        const val READY_TIMEOUT_MS = 12_000L
    }
}

internal fun cloudErrorMessage(code: String): String = when (code) {
    "auth" -> "설정에서 OpenAI API 키를 확인한 뒤 다시 시작해 주세요. (OA-01)"
    "quota" -> "세션 시간 또는 API 한도에 도달했습니다. 사용량과 한도를 확인해 주세요. (OA-02)"
    "config" -> "OpenAI 모델을 사용할 수 없습니다. API 프로젝트 설정을 확인해 주세요. (OA-03)"
    "upstream" -> "OpenAI에서 음성을 처리하지 못했습니다. 잠시 뒤 다시 시작해 주세요. (OA-04)"
    else -> "OpenAI 연결이 끊겼습니다. 네트워크를 확인하고 다시 시작해 주세요. (OA-05)"
}
