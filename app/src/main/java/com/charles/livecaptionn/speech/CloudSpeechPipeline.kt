package com.charles.livecaptionn.speech

import com.charles.livecaptionn.cloud.CaptionConnectionDiagnostics
import com.charles.livecaptionn.cloud.CloudCaptionEvent
import com.charles.livecaptionn.cloud.CloudCaptionSession
import com.charles.livecaptionn.cloud.CloudCaptionTask
import com.charles.livecaptionn.cloud.RELAY_STARTUP_TIMEOUT_MS
import com.charles.livecaptionn.cloud.pcm16Energy
import com.charles.livecaptionn.settings.AudioSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

internal class CloudSpeechPipeline(
    private val createSession: (CloudCaptionTask, String, (CloudCaptionEvent) -> Unit) -> CloudCaptionSession,
    private val task: CloudCaptionTask,
    private val language: String,
    private val nextId: () -> Long,
    private val publish: (Long, String, Boolean) -> Unit,
    private val discardDrafts: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val onResync: () -> Unit = {},
    private val onResponseStall: (Boolean) -> Unit = {},
    val diagnostics: CaptionConnectionDiagnostics? = null,
    private val metered: Boolean = false,
    private val playback: Boolean = true,
    private val onFirstSound: () -> Unit = {},
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private class Connection(
        val buffer: CloudCaptionBuffer,
        val captureAllowed: () -> Boolean,
        val sync: TranslationSync?,
        val response: CaptionResponseWatchdog
    ) {
        val readiness = CompletableDeferred<Boolean>()
        lateinit var session: CloudCaptionSession
        var readyAt: Long? = null
        val ready get() = readyAt != null
        var closed = false
        var soundSent = false
    }

    private class Recovery {
        val cancelled = CompletableDeferred<Unit>()
        var attempts = 0
        var nextAttemptAt = 0L
    }

    private val lock = Any()
    private var current: Connection? = null
    private var recovery: Recovery? = null
    private var pauseGeneration = 0L
    private var readyGeneration = 0L
    private var inputEnabled = true
    private var ended = false
    private var drainFailed = false
    private var lastResyncAt: Long? = null

    // 16 kHz mono PCM16. The 24 kHz interpolator needs one more input sample to
    // finish each 200 ms window. Shift the first read, keeping the 20/40 ms cadence.
    fun captureBytes(source: AudioSource): Int = when {
        task == CloudCaptionTask.TRANSCRIBE -> 100 * 32
        else -> synchronized(lock) {
            val frame = if (source == AudioSource.MIC) 40 * 32 else 20 * 32
            val sent = current?.sync?.sentBytes ?: 0L
            val read = if (sent % frame == 0L) frame + 2 else frame
            // A short read must not push every following window past its deadline.
            // Stop at the next window plus one sample, using only accepted bytes.
            if (sent == 0L) read else minOf(read, WINDOW_BYTES - ((sent - 2) % WINDOW_BYTES).toInt())
        }
    }

    /** A balance read belongs only to the connection that was ready when it began. */
    val readyConnectionId: Long? get() = synchronized(lock) {
        if (inputEnabled && current?.ready == true) readyGeneration else null
    }

    val isReady: Boolean get() = readyConnectionId != null

    /** Drop the old path even while a ticket or configuration is pending. */
    fun networkChanged() = synchronized(lock) {
        if (!inputEnabled) return@synchronized
        val connection = current ?: return@synchronized
        diagnostics?.fail("network_change")
        fail(connection, "connection")
    }

    // One coroutine owns all attempts. Only the first uninterrupted video handshake
    // may read the recorder locally. No PCM can reach the socket before Ready.
    suspend fun awaitReady(
        networkAvailable: () -> Boolean = { true },
        captureAllowed: () -> Boolean = { true },
        onRecovering: (String) -> Unit = {},
        onOpeningPlayback: ((Long) -> Unit)? = null
    ): Boolean {
        val generation = synchronized(lock) {
            if (!inputEnabled) return false
            if (current == null && recovery == null && !networkAvailable()) {
                recovery = Recovery()
            }
            pauseGeneration
        }
        var notified = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val retry = synchronized(lock) {
                if (!inputEnabled || generation != pauseGeneration) return false
                if (current?.ready == true) return true
                recovery
            }
            if (retry != null) {
                if (!notified) {
                    onRecovering("연결 복구 중")
                    notified = true
                }
                val wait = retry.nextAttemptAt - nowMs()
                if (captureAllowed() && (wait > 0 || !networkAvailable())) {
                    // Check consent during a long backoff. Pause and stop wake the wait immediately.
                    val poll = if (wait > 0) minOf(wait, PERMISSION_CHECK_MS) else NETWORK_CHECK_MS
                    val cancelled = withTimeoutOrNull(poll) {
                        retry.cancelled.await()
                    }
                    if (cancelled != null) return false
                    continue
                }
            }
            val connection = synchronized(lock) {
                if (!inputEnabled || generation != pauseGeneration || retry !== recovery) return false
                if (!captureAllowed()) {
                    stopFailed("permission")
                    return false
                }
                current ?: startConnection(captureAllowed)
            }
            // Each new connection has its own deadline. Time offline cannot consume it.
            val collect = if (playback && generation == 0L && retry == null) onOpeningPlayback else null
            val ready = withTimeoutOrNull(READY_TIMEOUT_MS) {
                // Poll below the native recorder's 800 ms capacity. A readiness event
                // always wakes the owner immediately, including pause, stop and failure.
                while (collect != null && withTimeoutOrNull(200L) { connection.readiness.await() } == null) {
                    val active = synchronized(lock) {
                        if (current === connection && inputEnabled && !captureAllowed()) stopFailed("permission")
                        current === connection && inputEnabled
                    }
                    if (!active) break
                    collect(nowMs())
                }
                connection.readiness.await()
            }
            if (ready == null) fail(connection, "connection")
            if (ready == true) {
                if (synchronized(lock) { current !== connection || !inputEnabled }) return false
                collect?.invoke(nowMs())
                return synchronized(lock) { current === connection && inputEnabled }
            }
        }
    }

    private fun startConnection(captureAllowed: () -> Boolean): Connection {
        val connection = Connection(CloudCaptionBuffer(task, nextId, publish), captureAllowed,
            if (task == CloudCaptionTask.TRANSLATE) TranslationSync() else null,
            CaptionResponseWatchdog(playback, onResponseStall))
        connection.session = createSession(task, language) { event -> receive(connection, event) }
        current = connection
        if (!connection.session.start()) fail(connection, "config")
        return connection
    }

    fun offerPcm(audio: ByteArray, length: Int): Boolean = synchronized(lock) {
        val connection = current ?: return@synchronized false
        if (!inputEnabled || !connection.ready) return@synchronized false
        if (length !in 2..audio.size || length % 2 != 0) {
            fail(connection, "config")
            return@synchronized false
        }
        val energy = pcm16Energy(audio, length)
        val hasSound = energy > 0L
        if (hasSound && !connection.soundSent) {
            if (!connection.captureAllowed()) {
                stopFailed("permission")
                return@synchronized false
            }
            diagnostics?.signalRead()
        }
        if (connection.session.offerPcm(audio, length)) {
            val hasSignal = energy >= length / 2L * 240L * 240L
            if (hasSound && !connection.soundSent) {
                connection.soundSent = true
                diagnostics?.signalSent()
                if (playback) onFirstSound()
            }
            connection.sync?.sent(length, hasSignal)
            connection.response.sent(length, hasSignal, hasSound, nowMs())
            return@synchronized true
        }
        fail(connection, "connection")
        false
    }

    // Only a current user action may interrupt a healthy socket waiting for captions.
    // The capture loop owns the replacement, including its network and permission checks.
    fun retryIfDelayed(): Boolean = synchronized(lock) {
        val connection = current ?: return@synchronized false
        if (!inputEnabled || !connection.ready || !connection.response.delayed ||
            !connection.captureAllowed()) return@synchronized false
        if (connection.buffer.atSentenceEnd) connection.buffer.finish()
        fail(connection, "connection", resync = true)
        true
    }

    fun pause() = synchronized(lock) {
        inputEnabled = false
        pauseGeneration++
        cancelRecovery()
        detach()
        discardDrafts()
    }

    fun resume() = synchronized(lock) {
        if (!ended) inputEnabled = true
    }

    fun endInput() = synchronized(lock) {
        inputEnabled = false
        ended = true
        cancelRecovery()
        if (current?.ready == false) detach()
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
                if (!inputEnabled || connection.ready) return@synchronized
                if (!connection.captureAllowed()) {
                    stopFailed("permission")
                    return@synchronized
                }
                connection.readyAt = nowMs()
                readyGeneration++
                connection.readiness.complete(true)
            }
            is CloudCaptionEvent.Committed -> if (connection.ready) connection.buffer.committed(event.id)
            is CloudCaptionEvent.Delta -> if (connection.ready) {
                if (event.text.isNotBlank()) connection.response.clear()
                connection.buffer.delta(event)
                if (inputEnabled && connection.sync != null) checkSync(connection, event.elapsedMs)
            }
            is CloudCaptionEvent.Final -> if (connection.ready) {
                if (event.text.isNotBlank()) connection.response.clear()
                connection.buffer.final(event)
            }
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

    private fun checkSync(connection: Connection, elapsedMs: Long?) {
        val now = nowMs()
        if (lastResyncAt?.let { now - it < RESYNC_COOLDOWN_MS } == true) return
        if (recovery != null && now - checkNotNull(connection.readyAt) < STABLE_MS) return
        val complete = connection.buffer.atSentenceEnd
        if (connection.sync?.shouldResync(elapsedMs, now, complete) != true) return
        if (complete) connection.buffer.finish()
        lastResyncAt = now
        onResync()
        // Use the same single-owner, consent-checked recovery as a blocked send.
        // It drops drafts and recorder backlog, and rejects callbacks from this connection.
        fail(connection, "backpressure", resync = true)
    }

    private fun fail(connection: Connection, code: String, resync: Boolean = false) = synchronized(lock) {
        if (current !== connection) return@synchronized
        val cause = connection.session.failureCode ?: code
        if (!inputEnabled || cause !in RECOVERABLE) {
            stopFailed(cause)
            return@synchronized
        }

        // Rapid disconnects keep their backoff. A healthy session gets a quick first retry.
        val now = nowMs()
        val stable = connection.readyAt?.let { now - it >= STABLE_MS } == true
        if (stable) cancelRecovery()
        val retry = recovery ?: Recovery().also { recovery = it }
        if (stable && cause == "renew") {
            // A trailing Korean period is still a draft until the next space arrives.
            // Preserve its existing line ID, never an unfinished word or a pending decimal.
            if (connection.buffer.atSentenceEnd) connection.buffer.finish()
            // A scheduled socket rotation is not a failed attempt. Keep the normal
            // permission and network checks, and back off if the replacement fails.
            retry.nextAttemptAt = now
        } else {
            val delay = if (resync && retry.attempts == 0) 0L else RETRY_DELAYS_MS[retry.attempts]
            retry.nextAttemptAt = now + delay
            retry.attempts = minOf(retry.attempts + 1, RETRY_DELAYS_MS.lastIndex)
        }
        detach()
        discardDrafts()
    }

    private fun cancelRecovery() {
        recovery?.cancelled?.complete(Unit)
        recovery = null
    }

    private fun stopFailed(code: String) {
        val report = inputEnabled
        // The transport can fail between closing input and awaiting the last caption.
        // Preserve that failure for finish() without issuing a second stop callback.
        drainFailed = true
        endInput()
        detach()
        discardDrafts()
        if (report) onFailure(cloudErrorMessage(code, metered))
    }

    private fun detach() {
        val connection = current ?: return
        current = null
        connection.response.clear()
        connection.readiness.complete(false)
        if (!connection.closed) connection.session.abort()
    }

    private companion object {
        const val WINDOW_BYTES = 200 * 32
        const val READY_TIMEOUT_MS = RELAY_STARTUP_TIMEOUT_MS + 1_000L
        const val PERMISSION_CHECK_MS = 1_000L
        const val STABLE_MS = 10_000L
        const val RESYNC_COOLDOWN_MS = 60_000L
        const val NETWORK_CHECK_MS = 250L
        val RETRY_DELAYS_MS = longArrayOf(500L, 1_000L, 2_000L, 5_000L, 10_000L, 20_000L, 30_000L)
        val RECOVERABLE = setOf("connection", "server", "backpressure", "renew")
    }
}

internal fun cloudErrorMessage(code: String, metered: Boolean = false): String = when (code) {
    "auth" -> "번역 서버에서 요청을 거부했습니다. 잠시 뒤 다시 시작해 주세요. (OA-01)"
    "busy" -> "이 계정에서 다른 작업이 진행 중입니다. 종료한 뒤 다시 시작해 주세요."
    "audio_wait" -> "첫 자막을 여러 번 받지 못했습니다. 영상이나 마이크 소리를 확인하고 1분 뒤 다시 시도해 주세요."
    "no_caption" -> if (metered) "첫 자막 응답이 없어 중지했습니다. 이번 연결 시간은 차감되지 않았습니다."
        else "첫 자막 응답이 없어 중지했습니다. 잠시 뒤 다시 시작해 주세요."
    "quota", "time_exhausted" -> when {
        !metered -> "서비스 사용량 한도에 도달했습니다. 나중에 다시 시작해 주세요. (OA-02)"
        code == "time_exhausted" -> "번역 시간을 모두 사용했습니다. 남은 번역 시간을 확인해 주세요. (OA-02)"
        else -> "사용 한도에 도달했습니다. 잔액이 남아 있으면 잠시 뒤 다시 시도해 주세요. (OA-02)"
    }
    "config" -> "서비스 설정을 확인할 수 없습니다. 나중에 다시 시작해 주세요. (OA-03)"
    "upstream" -> "음성을 처리하지 못했습니다. 잠시 뒤 다시 시작해 주세요. (OA-04)"
    "server" -> "서버에 연결하지 못했습니다. 잠시 뒤 다시 시작해 주세요. (OA-06)"
    "backpressure" -> "음성 전송이 지연됩니다. 네트워크를 확인하고 다시 시작해 주세요. (OA-07)"
    "permission" -> "녹음 권한을 허용한 뒤 다시 시작해 주세요."
    else -> "연결이 끊겼습니다. 네트워크를 확인하고 다시 시작해 주세요. (OA-05)"
}
