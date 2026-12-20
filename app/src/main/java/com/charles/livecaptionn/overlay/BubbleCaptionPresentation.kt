package com.charles.livecaptionn.overlay

import com.charles.livecaptionn.speech.RecognitionStatus

internal data class BubbleCaptionPresentation(
    val visible: Boolean,
    val message: OverlayCaptionMessage?,
    val expiresAtMs: Long?
)

/** Monotonic-clock presentation state: repeated flow emissions never restart a caption timer. */
internal class BubbleCaptionPresentationState {
    private var lastSeenKey: Pair<Long, String>? = null
    private var dismissedId: Long? = null
    private var retained: OverlayCaptionMessage? = null
    private var deadline: Long? = null

    /** Dismiss the segment that was tapped, including corrections with the same id. */
    fun dismiss(id: Long) {
        if (retained?.id != id) return
        dismissedId = id
        retained = null
        deadline = null
    }

    fun clear() {
        lastSeenKey = null
        dismissedId = null
        retained = null
        deadline = null
    }

    fun reduce(ui: OverlayUiState, durationMs: Int, nowMs: Long): BubbleCaptionPresentation {
        val recovering = overlayStatusLabel(ui) == RECOVERING_STATUS
        val unavailable = ui.stopping || ui.isPaused ||
            ui.status == RecognitionStatus.ERROR || (ui.status == RecognitionStatus.IDLE && !recovering)
        if (unavailable) {
            retained = null
            deadline = null
            return BubbleCaptionPresentation(false, null, null)
        }

        val newest = visibleOverlayMessages(ui).lastOrNull()
        if (recovering && retained?.isFinal == false) {
            retained = null
            deadline = null
        }
        // Do not filter the hidden item out of the list and redisplay an older caption.
        if (newest != null && newest.id == dismissedId) {
            retained = null
            deadline = null
            return BubbleCaptionPresentation(false, null, null)
        }
        val key = newest?.let { it.id to it.translatedText }
        if (key != null && key != lastSeenKey) {
            lastSeenKey = key
            retained = newest
            deadline = nowMs + durationMs.coerceIn(3000, 8000)
        } else if (newest != null && retained != null) {
            retained = newest
        }

        val busy = ui.recognizing || ui.translating || recovering
        if (!busy && deadline != null && nowMs >= deadline!!) {
            retained = null
            deadline = null
        }
        return BubbleCaptionPresentation(
            visible = retained != null,
            message = retained,
            expiresAtMs = if (busy) null else deadline
        )
    }
}
