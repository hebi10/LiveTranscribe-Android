package com.charles.livecaptionn.ui

internal enum class SetupStep { ACCOUNT, AUDIO_PERMISSION, OVERLAY_PERMISSION }

internal data class MainSetupState(
    val isVisible: Boolean = false,
    val accountReady: Boolean = false,
    val audioPermissionAction: AudioPermissionAction = AudioPermissionAction.GRANTED,
    val overlayPermissionNeeded: Boolean = false,
    val overlayPermissionRequired: Boolean = true
) {
    val totalSteps: Int get() = if (overlayPermissionRequired) 3 else 2
    val completedSteps: Int get() = (if (accountReady) 1 else 0) +
        (if (audioPermissionAction == AudioPermissionAction.GRANTED) 1 else 0) +
        (if (overlayPermissionRequired && !overlayPermissionNeeded) 1 else 0)
    val remainingSteps: Int get() = totalSteps - completedSteps
    val isComplete: Boolean get() = remainingSteps == 0
    val nextStep: SetupStep? get() = when {
        !isVisible -> null
        !accountReady -> SetupStep.ACCOUNT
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
        accountReady = !onlinePending && signedIn && accountReady && !accountBusy,
        audioPermissionAction = when {
            micPermissionGranted -> AudioPermissionAction.GRANTED
            audioPermissionSettingsRequired -> AudioPermissionAction.OPEN_SETTINGS
            else -> AudioPermissionAction.REQUEST
        },
        overlayPermissionNeeded = overlayPermissionRequired && !overlayPermissionGranted,
        overlayPermissionRequired = overlayPermissionRequired
    )
}
