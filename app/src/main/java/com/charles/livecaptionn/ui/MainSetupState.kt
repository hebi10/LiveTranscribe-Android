package com.charles.livecaptionn.ui

import com.charles.livecaptionn.translation.ModelSetupStage

internal enum class SetupStep { AUDIO_PERMISSION, OVERLAY_PERMISSION, MODELS, OPEN_AI_CONNECTION }

/** Completed requirements remain reviewable; permission actions never request a caption session. */
internal data class MainSetupState(
    val isVisible: Boolean = false,
    val modelStage: ModelSetupStage? = null,
    val modelMessage: String? = null,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    val currentFile: String? = null,
    val audioPermissionAction: AudioPermissionAction = AudioPermissionAction.GRANTED,
    val overlayPermissionNeeded: Boolean = false,
    val overlayPermissionRequired: Boolean = true,
    val openAiConnection: OpenAiConnection? = null
) {
    val totalSteps: Int get() = if (overlayPermissionRequired) 3 else 2
    val completedSteps: Int get() =
        (if (audioPermissionAction == AudioPermissionAction.GRANTED) 1 else 0) +
        (if (overlayPermissionRequired && !overlayPermissionNeeded) 1 else 0) +
        (if (openAiConnection == OpenAiConnection.PAIRED || modelStage == ModelSetupStage.READY) 1 else 0)
    val remainingSteps: Int get() = totalSteps - completedSteps
    val isComplete: Boolean get() = remainingSteps == 0
    val nextStep: SetupStep? get() = when {
        !isVisible -> null
        openAiConnection != null && openAiConnection != OpenAiConnection.PAIRED -> SetupStep.OPEN_AI_CONNECTION
        audioPermissionAction != AudioPermissionAction.GRANTED -> SetupStep.AUDIO_PERMISSION
        overlayPermissionRequired && overlayPermissionNeeded -> SetupStep.OVERLAY_PERMISSION
        openAiConnection == null && modelStage != ModelSetupStage.READY -> SetupStep.MODELS
        else -> null
    }

    val canPrepareModels: Boolean get() =
        modelStage == ModelSetupStage.NOT_DOWNLOADED || modelStage == ModelSetupStage.ERROR
    val canCancelModelPreparation: Boolean get() = modelStage == ModelSetupStage.DOWNLOADING
    val canResumeModelPreparation: Boolean get() = canPrepareModels && downloadedBytes > 0
    val downloadProgress: Float? get() = if (totalBytes > 0)
        (downloadedBytes.toDouble() / totalBytes).coerceIn(0.0, 1.0).toFloat() else null
}

internal fun MainUiState.setupState(
    startPending: Boolean = false,
    audioPermissionSettingsRequired: Boolean = false
): MainSetupState {
    if (runtime.running || runtime.stopping || startPending) return MainSetupState()
    val stage = translationModel.stage.takeUnless { usesOpenAi }
    return MainSetupState(
        isVisible = true,
        modelStage = stage,
        modelMessage = translationModel.message.takeIf { stage != null && stage != ModelSetupStage.READY },
        downloadedBytes = if (stage == null) 0 else translationModel.downloadedBytes.coerceAtLeast(0),
        totalBytes = if (stage == null) 0 else translationModel.totalBytes.coerceAtLeast(0),
        currentFile = translationModel.currentFile.takeIf { stage == ModelSetupStage.DOWNLOADING },
        audioPermissionAction = when {
            micPermissionGranted -> AudioPermissionAction.GRANTED
            audioPermissionSettingsRequired -> AudioPermissionAction.OPEN_SETTINGS
            else -> AudioPermissionAction.REQUEST
        },
        overlayPermissionNeeded = overlayPermissionRequired && !overlayPermissionGranted,
        overlayPermissionRequired = overlayPermissionRequired,
        openAiConnection = openAiConnection.takeIf { usesOpenAi }
    )
}
