package com.charles.livecaptionn.overlay

import com.charles.livecaptionn.speech.RecognitionStatus
import com.charles.livecaptionn.service.CaptionPhase
import com.charles.livecaptionn.service.captionPhaseLabel
import com.charles.livecaptionn.settings.CaptionDisplayMode
import com.charles.livecaptionn.settings.CorrectionHighlightPalette
import com.charles.livecaptionn.service.CaptionCorrectionRange

data class OverlayCaptionMessage(
    val id: Long,
    val originalText: String,
    val translatedText: String,
    val isFinal: Boolean,
    val correctionRanges: List<CaptionCorrectionRange> = emptyList(),
    val correctionHighlightUntilMs: Long = 0L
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
    val opacity: Float = 0.65f,
    val showOriginal: Boolean = true,
    val correctionColor: String = CorrectionHighlightPalette.DEFAULT_COLOR,
    val correctionHighlightEnabled: Boolean = true,
    val minimized: Boolean = false,
    val suggestedLanguageCode: String? = null,
    /** Optional local font and theme identifiers; no subscriptions. */
    val themeId: String = OverlayThemeCatalog.FREE_THEME_ID,
    val fontId: String = OverlayFontCatalog.FREE_FONT_ID,
    val remainingClock: String? = null,
    val timeWarning: String? = null
)


/** A normal collapsed overlay keeps only its 44dp header; notices reserve space only while present. */
internal fun showsOverlayNotice(ui: OverlayUiState): Boolean =
    !ui.minimized && (!ui.statusDetail.isNullOrBlank() || ui.timeWarning != null)

internal fun overlayNoticeText(ui: OverlayUiState): String =
    listOfNotNull(ui.timeWarning, ui.statusDetail?.trim()?.takeIf { it.isNotEmpty() })
        .joinToString("\n")

internal fun overlayStatusLabel(ui: OverlayUiState): String {
    val suggestion = when (ui.suggestedLanguageCode) {
        "en" -> "영어 전환 추천"
        "ja" -> "일본어 전환 추천"
        else -> null
    }
    val phase = captionPhaseLabel(ui.phase, ui.recognizing, ui.translating)
    if (ui.stopping) return phase
    val skipped = ui.skippedTranslations > 0 || ui.skippedSpeechSegments > 0
    return listOfNotNull(ui.remainingClock?.let { "$it 남음" },
        suggestion, phase, "일부 자막 생략".takeIf { skipped }).joinToString(" · ")
}

/** A bubble menu exposes actionable notices without changing the caption itself. */
internal fun bubbleStatusLabel(ui: OverlayUiState): String =
    listOfNotNull(overlayStatusLabel(ui), overlayNoticeText(ui).takeIf { it.isNotBlank() })
        .joinToString("\n")

/** Expansion is presentation-only; never save it as the user's preferred popup height. */
internal fun overlayExpandedMinHeightDp(ui: OverlayUiState?): Int? = when {
    ui?.controlsExpanded != true || ui.minimized -> null
    ui.suggestedLanguageCode != null -> 300
    else -> 220
}
