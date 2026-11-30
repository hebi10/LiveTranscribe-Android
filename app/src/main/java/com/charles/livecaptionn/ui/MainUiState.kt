package com.charles.livecaptionn.ui

import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.RecognitionLanguages
import com.charles.livecaptionn.translation.TranslationModelState
import com.charles.livecaptionn.translation.ModelSetupStage

enum class OpenAiConnection { UNAVAILABLE, UNPAIRED, PAIRED }

data class MainUiState(
    val settings: CaptionSettings = CaptionSettings(),
    val runtime: CaptionRuntimeState = CaptionRuntimeState(),
    val micPermissionGranted: Boolean = false,
    val overlayPermissionGranted: Boolean = false,
    val translationModel: TranslationModelState = TranslationModelState(),
    val openAiConnection: OpenAiConnection = OpenAiConnection.UNAVAILABLE,
    val openAiPairingBusy: Boolean = false,
    val openAiPairingError: String? = null
) {
    /** Automatic and fixed language modes share the same speech and translation model files. */
    val modelReady: Boolean get() = RecognitionLanguages.isValidMode(settings.sourceLanguageCode) &&
        translationModel.stage == ModelSetupStage.READY
    val translationReady: Boolean get() = modelReady
    val usesOpenAi: Boolean get() = settings.processingEngine == CaptionProcessingEngine.OPENAI
    val overlayPermissionRequired: Boolean get() = settings.captionPlacement != CaptionPlacement.SPLIT_SCREEN
    val placementSelectionEnabled: Boolean get() = !runtime.running && !runtime.stopping
    val canStart: Boolean get() =
        !openAiPairingBusy && (if (usesOpenAi) openAiConnection == OpenAiConnection.PAIRED else modelReady) &&
            (!overlayPermissionRequired || overlayPermissionGranted) && micPermissionGranted
}
