package com.charles.livecaptionn.ui

internal enum class SetupStep { AUDIO_PERMISSION, OVERLAY_PERMISSION, CLOUD_RELAY }

/** Completed requirements remain reviewable; permission actions never request a caption session. */
internal data class MainSetupState(
    val isVisible: Boolean = false,
    val audioPermissionAction: AudioPermissionAction = AudioPermissionAction.GRANTED,
    val overlayPermissionNeeded: Boolean = false,
    val overlayPermissionRequired: Boolean = true,
    val cloudRelayAvailable: Boolean = false,
) {
    val totalSteps: Int get() = if (overlayPermissionRequired) 3 else 2
    val completedSteps: Int get() =
        (if (audioPermissionAction == AudioPermissionAction.GRANTED) 1 else 0) +
        (if (overlayPermissionRequired && !overlayPermissionNeeded) 1 else 0) +
        (if (cloudRelayAvailable) 1 else 0)
    val remainingSteps: Int get() = totalSteps - completedSteps
    val isComplete: Boolean get() = remainingSteps == 0
    val nextStep: SetupStep? get() = when {
        !isVisible -> null
        !cloudRelayAvailable -> SetupStep.CLOUD_RELAY
        audioPermissionAction != AudioPermissionAction.GRANTED -> SetupStep.AUDIO_PERMISSION
        overlayPermissionRequired && overlayPermissionNeeded -> SetupStep.OVERLAY_PERMISSION
        else -> null
    }
}

internal fun MainUiState.setupState(
    startPending: Boolean = false,
    audioPermissionSettingsRequired: Boolean = false
): MainSetupState {
    if (runtime.running || runtime.stopping || startPending) return MainSetupState()
    return MainSetupState(
        isVisible = true,
        audioPermissionAction = when {
            micPermissionGranted -> AudioPermissionAction.GRANTED
            audioPermissionSettingsRequired -> AudioPermissionAction.OPEN_SETTINGS
            else -> AudioPermissionAction.REQUEST
        },
        overlayPermissionNeeded = overlayPermissionRequired && !overlayPermissionGranted,
        overlayPermissionRequired = overlayPermissionRequired,
        cloudRelayAvailable = onlineAvailable,
    )
}
