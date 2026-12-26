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

    /** Socket opening includes Play proof and the ticket. A signal may be music or noise.
     * Draw samples end at visible pre-draw, not physical presentation or semantic alignment. */
    data class Timing(
        val connectMs: Long?,
        val configurationMs: Long?,
        val maxReadToQueueMs: Long?,
        val maxQueuedBytes: Long,
        val firstSignalToDeltaMs: Long?,
        val renderMs: List<Long>
    )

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
            maxReadToQueueMs, maxQueuedBytes, firstSignalToDeltaMs, renderMs.toList())
    }

    @Volatile var lastFailure: Failure? = null
        private set
    private var started = 0L
    private var sent: Long? = null
    private var received: Long? = null
    private var read: Int? = null
    private var ended = true

    @Synchronized fun begin() {
        started = nowMs()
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
    @Synchronized fun signalSent() { if (firstSignalAt == null) firstSignalAt = sent }
    @Synchronized fun received() { received = nowMs() }

    @Synchronized fun translationReceived() {
        val at = received ?: return
        if (firstSignalToDeltaMs == null) firstSignalToDeltaMs = firstSignalAt?.let { at - it }
        // Several updates can land before a frame. Only time a still-current visible update.
        val current = ++revision
        onTranslationDrawn = { drawn(current, at) }
    }

    @Synchronized private fun drawn(current: Long, at: Long) {
        if (ended || current != revision || onTranslationDrawn == null) return
        onTranslationDrawn = null
        if (renderMs.size == 256) renderMs.removeFirst()
        renderMs.addLast(nowMs() - at)
    }

    @Synchronized fun end() { onTranslationDrawn = null }

    @Synchronized fun fail(code: String, socket: OpenAiSocket? = null) {
        if (ended) return
        ended = true
        val now = nowMs()
        val safe = when (code) {
            in PLAY_TICKET_ERRORS -> code
            "server", "connection", "backpressure", "network_change", "capture", "auth", "quota",
            "upstream", "permission", "config", "personal_key" -> code
            else -> return
        }
        lastFailure = Failure(safe, now - started, sent?.let { now - it }, received?.let { now - it },
            read, socket?.queuedBytes, socket?.closeCode)
    }
}
