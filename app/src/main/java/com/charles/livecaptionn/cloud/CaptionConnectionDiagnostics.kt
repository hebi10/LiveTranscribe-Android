package com.charles.livecaptionn.cloud

/**
 * Debugger-only snapshot. Retain one failure in RAM, no raw payloads, IDs, URLs or log calls.
 * Timing uses a monotonic clock so changing the phone clock does not distort the gaps.
 */
internal class CaptionConnectionDiagnostics(
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    data class Failure(
        val reason: String,
        val elapsedMs: Long,
        val sendGapMs: Long?,
        val receiveGapMs: Long?,
        val captureRead: Int?,
        val queuedBytes: Long?,
        val closeCode: Int?,
    )

    /** Socket opening includes the relay ticket exchange. A signal may be music or noise.
     * Draw samples end at visible pre-draw, not physical presentation or semantic alignment. */
    data class Timing(
        val connectMs: Long?,
        val configurationMs: Long?,
        val maxReadToQueueMs: Long?,
        val maxQueuedBytes: Long,
        val firstSignalToDeltaMs: Long?,
        val renderMs: List<Long>,
        val generation: Long,
        val consentToCaptureMs: Long?,
        val projectionToCaptureMs: Long?,
        val captureToConnectionMs: Long?,
        // All offsets below use this connection's start, including ticket exchange.
        val readyMs: Long?,
        val firstInputMs: Long?,
        val firstAcceptedMs: Long?,
        val firstResponseMs: Long?,
        val firstDrawMs: Long?
    )

    private var generation = 0L
    private var consentAt: Long? = null
    private var projectionAt: Long? = null
    private var captureAt: Long? = null
    private var consentToCaptureMs: Long? = null
    private var projectionToCaptureMs: Long? = null
    private var captureToConnectionMs: Long? = null
    private var firstInputAt: Long? = null
    private var firstResponseAt: Long? = null
    private var firstDrawAt: Long? = null
    private val previousConnections = ArrayDeque<Timing>()
    private var openedAt: Long? = null
    private var configuredAt: Long? = null
    private var readAt: Long? = null
    private var firstSignalAt: Long? = null
    private var firstSignalToDeltaMs: Long? = null
    private var maxReadToQueueMs: Long? = null
    private var maxQueuedBytes = 0L
    private val renderMs = ArrayDeque<Long>()
    private var revision = 0L
    @Volatile var onTranslationDrawn: (() -> Unit)? = null
        private set

    val timing: Timing get() = synchronized(this) {
        Timing(openedAt?.minus(started), openedAt?.let { configuredAt?.minus(it) },
            maxReadToQueueMs, maxQueuedBytes, firstSignalToDeltaMs, renderMs.toList(),
            generation, consentToCaptureMs, projectionToCaptureMs, captureToConnectionMs, configuredAt?.minus(started),
            firstInputAt?.minus(started), firstSignalAt?.minus(started),
            firstResponseAt?.minus(started), firstDrawAt?.minus(started))
    }

    @Volatile var lastFailure: Failure? = null
        private set
    private var started = 0L
    private var sent: Long? = null
    private var received: Long? = null
    private var read: Int? = null
    private var ended = true

    @Synchronized fun consentGranted() {
        consentAt = nowMs()
        projectionAt = null
        captureAt = null
    }

    @Synchronized fun projectionGranted() { projectionAt = nowMs() }
    @Synchronized fun captureStarted() { captureAt = nowMs() }

    @Synchronized fun begin() {
        if (generation > 0) {
            if (previousConnections.size == 8) previousConnections.removeFirst()
            previousConnections.addLast(timing)
        }
        generation++
        started = nowMs()
        consentToCaptureMs = consentAt?.let { captureAt?.minus(it) }
        projectionToCaptureMs = projectionAt?.let { captureAt?.minus(it) }
        captureToConnectionMs = captureAt?.let { started - it }
        firstInputAt = null
        firstResponseAt = null
        firstDrawAt = null
        sent = null
        received = null
        read = null
        ended = false
        openedAt = null
        configuredAt = null
        readAt = null
        firstSignalAt = null
        firstSignalToDeltaMs = null
        maxReadToQueueMs = null
        maxQueuedBytes = 0L
        renderMs.clear()
        onTranslationDrawn = null
    }

    @Synchronized fun opened() { openedAt = nowMs() }
    @Synchronized fun ready() { configuredAt = nowMs() }
    @Synchronized fun captureRead(result: Int) {
        read = result
        readAt = if (result > 0) nowMs() else null
    }
    @Synchronized fun sent(queuedBytes: Long) {
        val now = nowMs()
        sent = now
        readAt?.let {
            maxReadToQueueMs = maxOf(maxReadToQueueMs ?: 0L, now - it)
            maxQueuedBytes = maxOf(maxQueuedBytes, queuedBytes)
            readAt = null
        }
    }
    @Synchronized fun signalRead() {
        if (!ended && firstInputAt == null) firstInputAt = readAt ?: nowMs()
    }
    @Synchronized fun signalSent() {
        if (!ended && firstSignalAt == null) firstSignalAt = sent?.takeIf { it >= (firstInputAt ?: started) }
    }
    @Synchronized fun received() { received = nowMs() }

    @Synchronized fun translationReceived() {
        val at = received ?: return
        if (ended) return
        if (firstResponseAt == null) {
            firstResponseAt = at
            firstSignalToDeltaMs = firstSignalAt?.let { at - it }
        }
        // Several updates can land before a frame. Only time a still-current visible update.
        val current = ++revision
        onTranslationDrawn = { drawn(current, at) }
    }

    @Synchronized private fun drawn(current: Long, at: Long) {
        if (ended || current != revision || onTranslationDrawn == null) return
        onTranslationDrawn = null
        if (renderMs.size == 256) renderMs.removeFirst()
        val now = nowMs()
        if (firstDrawAt == null) firstDrawAt = now
        renderMs.addLast(now - at)
    }

    @Synchronized fun end() { ended = true; onTranslationDrawn = null }

    @Synchronized fun fail(code: String, socket: OpenAiSocket? = null) {
        if (ended) return
        ended = true
        val now = nowMs()
        val safe = when (code) {
            "server", "connection", "backpressure", "network_change", "capture", "auth", "quota", "busy",
            "upstream", "permission", "config", "no_caption", "audio_wait", "time_exhausted" -> code
            else -> return
        }
        lastFailure = Failure(safe, now - started, sent?.let { now - it }, received?.let { now - it },
            read, socket?.queuedBytes, socket?.closeCode)
    }
}
