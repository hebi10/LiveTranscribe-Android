package com.charles.livecaptionn.settings

enum class CaptionProcessingEngine { OFFLINE, OPENAI }

enum class CaptionTask { TRANSLATE, TRANSCRIBE }

data class CaptionSettings(
    val sourceLanguageCode: String = RecognitionLanguages.AUTO,
    val targetLanguageCode: String = "ko",
    val textSizeSp: Float = 18f,
    val overlayOpacity: Float = DEFAULT_OVERLAY_OPACITY,
    val showOriginal: Boolean = false,
    val captionDisplayMode: CaptionDisplayMode = CaptionDisplayMode.CAPTIONS,
    val readingFocusMode: Boolean = false,
    val stableCaptions: Boolean = true,
    val overlayControlsExpanded: Boolean = false,
    val overlayX: Int = 24,
    val overlayY: Int = 260,
    val overlayMinimized: Boolean = false,
    val bubbleSide: BubbleSide = BubbleSide.RIGHT,
    val bubbleY: Int = 260,
    val bubbleHoldMs: Int = BubbleCaptionOptions.DEFAULT_DURATION_MS,
    val bubbleTextSizeSp: Float = BubbleCaptionOptions.DEFAULT_TEXT_SIZE_SP,
    val bubbleShowOriginal: Boolean = false,
    val audioSource: AudioSource = AudioSource.SYSTEM,
    val overlayWidthDp: Int = DEFAULT_OVERLAY_WIDTH_DP,
    val overlayHeightDp: Int = DEFAULT_OVERLAY_HEIGHT_DP,
    val overlayThemeId: String = "default",
    val overlayFontId: String = "default",
    val saveHistory: Boolean = false,
    val captionPlacement: CaptionPlacement = CaptionPlacement.POPUP,
    val appThemeMode: AppThemeMode = AppThemeMode.DARK,
    val aiCorrectionEnabled: Boolean = true,
    val correctionHighlightEnabled: Boolean = true,
    val correctionHighlightColor: String = CorrectionHighlightPalette.DEFAULT_COLOR,
    val correctionHighlightDurationMs: Int = CorrectionHighlightPalette.DEFAULT_DURATION_MS,
    val processingEngine: CaptionProcessingEngine = CaptionProcessingEngine.OPENAI,
    val task: CaptionTask = CaptionTask.TRANSLATE,
    val duration: TranslationDuration = TranslationDuration.DEFAULT
) {
    companion object {
        const val DEFAULT_OVERLAY_OPACITY = 0.92f
        const val DEFAULT_OVERLAY_WIDTH_DP = 340
        const val DEFAULT_OVERLAY_HEIGHT_DP = 160
        const val MIN_OVERLAY_WIDTH_DP = 180
        const val MIN_OVERLAY_HEIGHT_DP = 80
    }
}

