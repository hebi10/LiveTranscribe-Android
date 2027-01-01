package com.charles.livecaptionn.overlay

import com.charles.livecaptionn.speech.PLAYBACK_WAITING_HINT
import com.charles.livecaptionn.speech.RecognitionStatus
import com.charles.livecaptionn.service.CaptionPhase
import com.charles.livecaptionn.service.captionPhaseLabel
import com.charles.livecaptionn.settings.CaptionDisplayMode
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CorrectionHighlightPalette
import com.charles.livecaptionn.service.CaptionCorrectionRange

data class OverlayCaptionMessage(
    val id: Long,
    val originalText: String,
    val translatedText: String,
    val isFinal: Boolean,
    val correctionRanges: List<CaptionCorrectionRange> = emptyList(),
    val correctionHighlightUntilMs: Long = 0L,
    val liveTranslation: Boolean = false,
    val onTranslationDrawn: (() -> Unit)? = null
)

data class OverlayUiState(
    val originalText: String = "",
    val translatedText: String = "",
    val transcriptText: String = "",
    /** Source and translation snapshots are always taken from the same runtime line. */
    val messages: List<OverlayCaptionMessage> = emptyList(),
    val displayMode: CaptionDisplayMode = CaptionDisplayMode.CAPTIONS,
    val readingFocusMode: Boolean = false,
    val stableCaptions: Boolean = true,
    val recognizing: Boolean = false,
    val translating: Boolean = false,
    val controlsExpanded: Boolean = false,
    val status: RecognitionStatus = RecognitionStatus.IDLE,
    val phase: CaptionPhase = CaptionPhase.IDLE,
    val stopping: Boolean = false,
    /** Details for local capture, recognition, translation, or storage failures. */
    val statusDetail: String? = null,
    val information: String? = null,
    val skippedTranslations: Int = 0,
    val skippedSpeechSegments: Int = 0,
    val textSizeSp: Float = 18f,
    val opacity: Float = CaptionSettings.DEFAULT_OVERLAY_OPACITY,
    val showOriginal: Boolean = true,
    val correctionColor: String = CorrectionHighlightPalette.DEFAULT_COLOR,
    val correctionHighlightEnabled: Boolean = true,
    val minimized: Boolean = false,
    val suggestedLanguageCode: String? = null,
    /** Optional local font and theme identifiers; no subscriptions. */
    val themeId: String = OverlayThemeCatalog.FREE_THEME_ID,
    val fontId: String = OverlayFontCatalog.FREE_FONT_ID,
    val remainingMinutes: Int? = null,
    val canReconnect: Boolean = false,
    val reconnectRevision: Long = 0L,
    val playbackGuide: String? = null,
    val meteredTimes: String? = null
)


/** Capture notices replace the normal status without replacing the caption. */
internal fun showsOverlayNotice(ui: OverlayUiState): Boolean =
    !ui.minimized && !ui.statusDetail.isNullOrBlank()

internal val OverlayUiState.isPaused: Boolean
    get() = phase == CaptionPhase.PAUSED || status == RecognitionStatus.PAUSED

internal const val RECOVERING_STATUS = "다시 연결 중"
internal const val NO_SPEECH_STATUS = PLAYBACK_WAITING_HINT
internal const val DELAYED_STATUS = "자막 응답 지연"

internal fun overlayStatusLabel(ui: OverlayUiState): String {
    val detail = ui.statusDetail?.trim().orEmpty()
    return when {
        ui.stopping || ui.phase == CaptionPhase.STOPPING -> CaptionPhase.STOPPING.label
        ui.phase == CaptionPhase.ERROR -> CaptionPhase.ERROR.label
        ui.isPaused -> "일시정지됨"
        detail == "연결 복구 중" || detail == RECOVERING_STATUS -> RECOVERING_STATUS
        detail == NO_SPEECH_STATUS -> NO_SPEECH_STATUS
        ui.canReconnect -> DELAYED_STATUS
        ui.playbackGuide != null -> ui.playbackGuide
        ui.suggestedLanguageCode == "en" -> "영어 전환 추천"
        ui.suggestedLanguageCode == "ja" -> "일본어 전환 추천"
        ui.translating -> "번역 중"
        ui.recognizing -> "음성 인식 중"
        else -> ui.phase.label
    }
}

internal fun overlayNoticeDetail(ui: OverlayUiState): String? =
    ui.statusDetail?.trim()?.takeUnless {
        ui.canReconnect || it.isBlank() || it == NO_SPEECH_STATUS || it == RECOVERING_STATUS || it == "연결 복구 중"
    }

/** Extra diagnostics belong to the open settings menu, never the floating status. */
internal fun bubbleStatusLabel(ui: OverlayUiState): String {
    val status = overlayStatusLabel(ui)
    if (ui.stopping || ui.isPaused || status == RECOVERING_STATUS ||
        status == NO_SPEECH_STATUS || status == DELAYED_STATUS) return status
    val skipped = ui.skippedTranslations > 0 || ui.skippedSpeechSegments > 0
    val phase = if (ui.phase == CaptionPhase.PROCESSING) captionPhaseLabel(ui.phase, ui.recognizing, ui.translating)
        else status
    return listOfNotNull(phase, "일부 자막 생략".takeIf { skipped }, overlayNoticeDetail(ui)).joinToString("\n")
}
