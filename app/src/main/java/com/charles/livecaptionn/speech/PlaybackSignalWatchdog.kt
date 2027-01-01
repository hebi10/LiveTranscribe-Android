package com.charles.livecaptionn.speech

internal const val PLAYBACK_SILENCE_MS = 3_000L
internal const val PLAYBACK_WAITING_HINT = "재생 소리 대기 중"
internal const val PLAYBACK_HELP = "다른 앱에서 영상을 재생해 보세요. 소리 캡처가 제한되면 자막이 나오지 않습니다."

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
        if (!showingHint && nowMs - since >= PLAYBACK_SILENCE_MS) {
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
