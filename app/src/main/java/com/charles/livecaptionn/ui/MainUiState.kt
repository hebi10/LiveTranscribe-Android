package com.charles.livecaptionn.ui

import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionSettings

data class MainUiState(
    val settings: CaptionSettings = CaptionSettings(),
    val runtime: CaptionRuntimeState = CaptionRuntimeState(),
    val micPermissionGranted: Boolean = false,
    val overlayPermissionGranted: Boolean = false,
    val cloudRelayAvailable: Boolean = false,
) {
    val hasLastCaptions: Boolean get() = !runtime.running && !runtime.stopping && runtime.transcriptLines.isNotEmpty()
    val onlineAvailable: Boolean get() = cloudRelayAvailable
    val overlayPermissionRequired: Boolean get() = settings.captionPlacement != CaptionPlacement.SPLIT_SCREEN
    val placementSelectionEnabled: Boolean get() = !runtime.running && !runtime.stopping
    val canStart: Boolean get() =
        onlineAvailable &&
            (!overlayPermissionRequired || overlayPermissionGranted) && micPermissionGranted
}

internal fun MainUiState.captionErrorCode(message: String): String? = when {
    "(OA-" in message -> null
    else -> "CAP-03"
}

internal fun MainUiState.canShowHomeOffer(startPending: Boolean): Boolean =
    !startPending && !runtime.running && !runtime.stopping
