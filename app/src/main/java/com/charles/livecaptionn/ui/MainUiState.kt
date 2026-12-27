package com.charles.livecaptionn.ui

import com.charles.livecaptionn.cloud.PLAY_TICKET_ERRORS
import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.settings.RecognitionLanguages
import com.charles.livecaptionn.speech.cloudErrorMessage
import com.charles.livecaptionn.translation.TranslationModelState
import com.charles.livecaptionn.translation.ModelSetupStage

data class MainUiState(
    val settings: CaptionSettings = CaptionSettings(),
    val runtime: CaptionRuntimeState = CaptionRuntimeState(),
    val micPermissionGranted: Boolean = false,
    val overlayPermissionGranted: Boolean = false,
    val translationModel: TranslationModelState = TranslationModelState(),
    val cloudRelayAvailable: Boolean = false,
    val hasOpenAiApiKey: Boolean = false,
    val usesPersonalKey: Boolean = false,
    val openAiKeyBusy: Boolean = false,
    val openAiKeyError: String? = null,
    val recognitionModel: TranslationModelState = TranslationModelState()
) {
    val selectedOfflineModel: TranslationModelState get() =
        if (settings.task == CaptionTask.TRANSCRIBE) recognitionModel else translationModel
    val activeModelDownload: Pair<CaptionTask, TranslationModelState>? get() = when {
        translationModel.stage == ModelSetupStage.DOWNLOADING -> CaptionTask.TRANSLATE to translationModel
        recognitionModel.stage == ModelSetupStage.DOWNLOADING -> CaptionTask.TRANSCRIBE to recognitionModel
        else -> null
    }
    val modelReady: Boolean get() = RecognitionLanguages.isValidMode(settings.sourceLanguageCode) &&
        selectedOfflineModel.stage == ModelSetupStage.READY
    val translationReady: Boolean get() = RecognitionLanguages.isValidMode(settings.sourceLanguageCode) &&
        translationModel.stage == ModelSetupStage.READY
    val hasLastCaptions: Boolean get() = !runtime.running && !runtime.stopping && runtime.transcriptLines.isNotEmpty()
    val usesOpenAi: Boolean get() = settings.processingEngine == CaptionProcessingEngine.OPENAI
    val onlineAvailable: Boolean get() = !openAiKeyBusy &&
        if (usesPersonalKey) hasOpenAiApiKey else cloudRelayAvailable
    val overlayPermissionRequired: Boolean get() = settings.captionPlacement != CaptionPlacement.SPLIT_SCREEN
    val placementSelectionEnabled: Boolean get() = !runtime.running && !runtime.stopping
    val canStart: Boolean get() =
        (if (usesOpenAi) onlineAvailable else modelReady) &&
            (!overlayPermissionRequired || overlayPermissionGranted) && micPermissionGranted
}

internal fun MainUiState.isPublicPlayError(message: String): Boolean =
    usesOpenAi && !usesPersonalKey && PLAY_TICKET_ERRORS.any { message == cloudErrorMessage(it) }

internal fun MainUiState.captionErrorCode(message: String): String? = when {
    // Startup can fail before the runtime switches from the previous session's engine.
    "(OA-" in message -> null
    runtime.processingEngine == CaptionProcessingEngine.OPENAI -> "CAP-03"
    settings.audioSource == AudioSource.MIC -> "CAP-02"
    else -> "CAP-01"
}

/** A shared file can look incomplete until the selected task has verified its own model set. */
internal fun MainUiState.modelDetails(task: CaptionTask): MainSetupState? {
    val model = if (task == CaptionTask.TRANSCRIBE) recognitionModel else translationModel
    val selected = !usesOpenAi && settings.task == task
    if (!selected && model.stage != ModelSetupStage.READY && model.stage != ModelSetupStage.DOWNLOADING) return null
    return MainSetupState(modelTask = task, modelStage = model.stage,
        downloadedBytes = model.downloadedBytes, totalBytes = model.totalBytes)
}

/** A download may keep running after switching task or engine. */
internal fun MainUiState.canShowHomeOffer(startPending: Boolean): Boolean =
    !startPending && !runtime.running && !runtime.stopping && !openAiKeyBusy &&
        activeModelDownload == null && (usesOpenAi ||
        (translationModel.stage != ModelSetupStage.CHECKING && recognitionModel.stage != ModelSetupStage.CHECKING))
