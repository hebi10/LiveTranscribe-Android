package com.charles.livecaptionn.speech

import com.charles.livecaptionn.cloud.pcm16Energy

/** One translation connection. Compare accepted PCM with the provider's frame clock.
 *  Never infer lag from time without text (silence, music or a long sentence).
 */
internal class TranslationSync {
    var sentBytes = 0L
        private set
    private var lastSignal: Long? = null
    private var position = -1L
    private var lastObservation = 0L
    private var since = 0L
    private var severeSince: Long? = null
    private var observations = 0
    private var peakLag = 0L
    private var bestLag = Long.MAX_VALUE

    fun sent(audio: ByteArray, length: Int) {
        sentBytes += length
        if (pcm16Energy(audio, length) >= length / 2L * 240L * 240L) {
            lastSignal = sentBytes / BYTES_PER_MS
        }
    }

    fun shouldResync(elapsedMs: Long?, now: Long, sentenceEnd: Boolean): Boolean {
        val inputMs = sentBytes / BYTES_PER_MS
        if (elapsedMs == null || elapsedMs < position || elapsedMs > inputMs ||
            lastSignal?.let { inputMs - it <= 800 } != true) {
            observations = 0
            return false
        }
        // Several consecutive pieces of text can belong to one 200 ms frame.
        if (elapsedMs == position) return false
        position = elapsedMs
        val lag = inputMs - elapsedMs
        bestLag = minOf(bestLag, lag)
        // A burst of old events after a stall may already be catching up.
        if (now - lastObservation > 2_500 || lag < peakLag - 400) observations = 0
        lastObservation = now
        if (lag < 3_000) {
            observations = 0
            return false
        }
        if (observations == 0) {
            since = now
            peakLag = lag
            severeSince = null
        }
        observations++
        severeSince = if (lag >= 5_000) severeSince ?: now else null
        peakLag = maxOf(peakLag, lag)
        if (observations < 3 || now - since < 2_000) return false

        // Prefer a complete sentence and require deterioration over this session's baseline.
        // In unpunctuated speech allow extra time to finish before a last-resort reset.
        if (sentenceEnd && lag - bestLag >= 600) return true
        val severeStart = severeSince ?: return false
        return now - severeStart >= (if (sentenceEnd) 2_000 else 4_000)
    }

    private companion object {
        const val BYTES_PER_MS = 32L // 16 kHz mono PCM16
    }
}
