package com.charles.livecaptionn.speech

/** Reports the start and end of each sustained loss of playback signal. */
internal class PlaybackSignalWatchdog(private val showNoSignal: (Boolean) -> Unit) {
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
            showNoSignal(true)
        }
    }

    fun reset() {
        silentSinceMs = null
        if (showingHint) {
            showingHint = false
            showNoSignal(false)
        }
    }
}
