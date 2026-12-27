package com.charles.livecaptionn.speech

internal const val PLAYBACK_WAITING_HINT = "재생 소리 대기 중"

/** Reports the start and end of each sustained loss of playback signal. */
internal class PlaybackSignalWatchdog(private val onHint: (String?) -> Unit) {
    private var silentSinceMs: Long? = null
    private var showingHint = false

    fun observe(hasSignal: Boolean, nowMs: Long) {
        if (hasSignal) {
            reset()
            return
        }
        val since = silentSinceMs ?: nowMs.also { silentSinceMs = it }
        if (!showingHint && nowMs - since >= 3_000L) {
            showingHint = true
            onHint(PLAYBACK_WAITING_HINT)
        }
    }

    fun reset() {
        silentSinceMs = null
        if (showingHint) {
            showingHint = false
            onHint(null)
        }
    }
}
