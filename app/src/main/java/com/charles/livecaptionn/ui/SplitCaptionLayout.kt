package com.charles.livecaptionn.ui

import com.charles.livecaptionn.overlay.OverlayCaptionMessage
import com.charles.livecaptionn.overlay.visibleOverlayMessages
import com.charles.livecaptionn.service.CaptionPhase
import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.service.buildOverlayUiState
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CaptionTask

internal data class SplitCaptionPresentation(
    val status: String,
    val messages: List<OverlayCaptionMessage>,
    val reconnecting: Boolean,
    val paused: Boolean
)

internal fun splitCaptionPresentation(
    runtime: CaptionRuntimeState,
    settings: CaptionSettings,
    startPending: Boolean = false
): SplitCaptionPresentation {
    val phase = runtime.phase
    val live = runtime.running && !startPending &&
        (phase == CaptionPhase.PREPARING || phase == CaptionPhase.WAITING || phase == CaptionPhase.PROCESSING)
    val hint = runtime.captureHint?.takeIf { live && it.isNotBlank() }
    val reconnecting = hint == "연결 복구 중" || hint == "다시 연결 중"
    val paused = runtime.running && phase == CaptionPhase.PAUSED && !startPending
    val overlay = buildOverlayUiState(runtime, settings)
    // Filter drafts before applying the one/two-caption limit. A draft must not displace the last final.
    val messages = visibleOverlayMessages(if (reconnecting || paused) overlay.copy(stableCaptions = true) else overlay)
    val translating = runtime.captionTask == CaptionTask.TRANSLATE
    val status = when {
        phase == CaptionPhase.STOPPING -> "종료 중"
        startPending -> "시작 준비 중"
        phase == CaptionPhase.ERROR -> phase.label
        paused -> "일시정지됨"
        reconnecting -> "다시 연결 중"
        hint != null -> hint
        !runtime.running && messages.isNotEmpty() -> if (translating) "번역 완료" else "자막 완료"
        !runtime.running -> "분할 자막"
        phase == CaptionPhase.PREPARING ->
            if (runtime.processingEngine == CaptionProcessingEngine.OPENAI) "연결 중" else "음성 인식 준비 중"
        translating && (runtime.translating || runtime.processingEngine == CaptionProcessingEngine.OPENAI) -> "번역 중"
        runtime.recognizing || runtime.processingEngine == CaptionProcessingEngine.OPENAI -> "음성 인식 중"
        else -> "음성 대기 중"
    }
    return SplitCaptionPresentation(status, messages, reconnecting, paused)
}

/** Short status in narrow or short split windows; controls retain 48dp touch targets. */
internal fun isSplitCaptionCompact(widthDp: Float, heightDp: Float): Boolean =
    widthDp < 320f || heightDp < 300f

/** Drop the optional app icon before the picker label can wrap at large font scales. */
internal fun showSplitPickerBar(widthDp: Float, heightDp: Float, fontScale: Float): Boolean =
    !isSplitCaptionCompact(widthDp, heightDp) && widthDp >= 152f + 128f * fontScale
