package com.charles.livecaptionn.speech

internal const val CAPTION_RESPONSE_WAIT = "소리가 들어오지만 자막 응답이 늦습니다."

/** Only accepted PCM advances this connection. A signal may be music, so never retry on a timer. */
internal class CaptionResponseWatchdog(
    private var awaitingFirst: Boolean,
    private val onChange: (Boolean) -> Unit
) {
    private var firstSoundAt: Long? = null
    private var silentSince: Long? = null
    private var signalBytes = 0
    private var quietBytes = 0
    var delayed = false
        private set

    fun sent(length: Int, hasSignal: Boolean, hasSound: Boolean, nowMs: Long) {
        if (awaitingFirst) {
            if (hasSound) {
                if (firstSoundAt == null) firstSoundAt = nowMs
                silentSince = null
            } else {
                val since = silentSince ?: nowMs.also { silentSince = it }
                // Keep short pauses between words. At three seconds the playback hint takes over.
                if (nowMs - since >= PLAYBACK_SILENCE_MS) {
                    resetWait()
                    return
                }
            }
            val since = firstSoundAt ?: return
            if (nowMs - since >= 8_000L) warn()
            if (delayed) return
        }
        // Preserve the sustained-signal guard for stalls after the first caption.
        if (hasSignal) {
            quietBytes = 0
            if (delayed) return
            signalBytes += length
            if (signalBytes >= 20 * PCM_BYTES_PER_SECOND) warn()
        } else if (signalBytes > 0) {
            quietBytes += length
            if (quietBytes >= 2 * PCM_BYTES_PER_SECOND) {
                signalBytes = 0
                quietBytes = 0
                if (!awaitingFirst) resetWait()
            }
        }
    }

    private fun warn() {
        if (delayed) return
        delayed = true
        onChange(true)
    }

    fun clear() {
        awaitingFirst = false
        resetWait()
    }

    private fun resetWait() {
        firstSoundAt = null
        signalBytes = 0
        quietBytes = 0
        if (delayed) {
            delayed = false
            onChange(false)
        }
    }

    private companion object {
        const val PCM_BYTES_PER_SECOND = 16_000 * 2
    }
}
