package com.charles.livecaptionn.ui

import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionSettings

data class MainUiState(
    val settings: CaptionSettings = CaptionSettings(),
    val runtime: CaptionRuntimeState = CaptionRuntimeState(),
    val micPermissionGranted: Boolean = false,
    val overlayPermissionGranted: Boolean = false,
    val signedIn: Boolean = false,
    val accountReady: Boolean = false,
    val accountBusy: Boolean = false,
    val balanceSeconds: Long? = null,
    val onlinePending: Boolean = false
) {
    val hasLastCaptions: Boolean get() = !runtime.running && !runtime.stopping && runtime.transcriptLines.isNotEmpty()
    val overlayPermissionRequired: Boolean get() = settings.captionPlacement != CaptionPlacement.SPLIT_SCREEN
    val placementSelectionEnabled: Boolean get() = !runtime.running && !runtime.stopping
    val canStart: Boolean get() = com.charles.livecaptionn.settings.RecognitionLanguages.isValidMode(settings.sourceLanguageCode) &&
        !onlinePending && signedIn && accountReady && !accountBusy &&
        (!overlayPermissionRequired || overlayPermissionGranted) && micPermissionGranted
}

internal fun MainUiState.canShowHomeOffer(startPending: Boolean): Boolean =
    !startPending && !runtime.running && !runtime.stopping && !accountBusy
