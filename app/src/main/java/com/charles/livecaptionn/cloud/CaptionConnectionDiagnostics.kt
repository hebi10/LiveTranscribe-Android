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
    }

    @Synchronized fun captureRead(result: Int) { read = result }
    @Synchronized fun sent() { sent = nowMs() }
    @Synchronized fun received() { received = nowMs() }

    @Synchronized fun fail(code: String, socket: OpenAiSocket? = null) {
        if (ended) return
        ended = true
        val now = nowMs()
        val safe = when (code) {
            in PLAY_TICKET_ERRORS -> code
            "server", "connection", "backpressure", "network_change", "capture", "auth", "quota",
            "upstream", "permission", "config" -> code
            else -> return
        }
        lastFailure = Failure(safe, now - started, sent?.let { now - it }, received?.let { now - it },
            read, socket?.queuedBytes, socket?.closeCode)
    }
}
