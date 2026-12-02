package com.charles.livecaptionn.speech

import com.charles.livecaptionn.cloud.CloudCaptionClient
import com.charles.livecaptionn.cloud.CloudCaptionEvent
import com.charles.livecaptionn.cloud.CloudCaptionSession
import com.charles.livecaptionn.cloud.CloudCaptionTask
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal class CloudSpeechPipeline(
    private val client: CloudCaptionClient,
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
        connection.session = client.createSession(task, language) { event -> receive(connection, event) }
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
        val connection = synchronized(lock) { current }
        if (connection?.ready == true) {
            val drained = connection.session.finish()
            synchronized(lock) {
                if (drained && current === connection && !connection.closed) {
                    connection.buffer.finish()
                }
                if (current === connection) detach()
                discardDrafts()
            }
            return drained
        } else {
            abort()
            return true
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
        endInput()
        detach()
        if (report) {
            discardDrafts()
            onFailure(cloudErrorMessage(code))
        }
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

private fun cloudErrorMessage(code: String): String = when (code) {
    "auth" -> "OpenAI API 키 인증에 실패했습니다. 등록한 키를 확인해 주세요."
    "quota" -> "OpenAI 사용 시간 또는 API 사용량 한도에 도달했습니다."
    "config" -> "OpenAI에서 선택한 모델을 사용할 수 없습니다. API 프로젝트 설정을 확인해 주세요."
    "upstream" -> "OpenAI에서 음성 처리를 완료하지 못했습니다. 잠시 뒤 다시 시작해 주세요."
    else -> "OpenAI 연결이 끊겼습니다. 네트워크를 확인하고 다시 시작해 주세요."
}
