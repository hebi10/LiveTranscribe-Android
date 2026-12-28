package com.charles.livecaptionn.speech

internal const val CAPTION_RESPONSE_WAIT = "소리가 들어오지만 자막 응답이 늦습니다."

/** Counts only accepted PCM. Music can also cross the threshold, so never reconnect on a timer. */
internal class CaptionResponseWatchdog(private val onChange: (Boolean) -> Unit) {
    private var signalBytes = 0
    private var quietBytes = 0
    var delayed = false
        private set

    fun sent(length: Int, hasSignal: Boolean) {
        if (hasSignal) {
            quietBytes = 0
            if (delayed) return
            signalBytes += length
            if (signalBytes >= 20 * PCM_BYTES_PER_SECOND) {
                delayed = true
                onChange(true)
            }
        } else if (signalBytes > 0) {
            quietBytes += length
            if (quietBytes >= 2 * PCM_BYTES_PER_SECOND) clear()
        }
    }

    fun clear() {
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
