package com.charles.livecaptionn.ui

import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionPlacement
import org.junit.Assert.*
import org.junit.Test

class CaptionPlacementSetupTest {
    private val ready = MainUiState(micPermissionGranted = true, overlayPermissionGranted = false,
        cloudRelayAvailable = true)

    @Test fun splitNeedsAudioAndRelayButNeverOverlayPermission() {
        for (source in AudioSource.entries) {
            val split = ready.copy(settings = ready.settings.copy(captionPlacement = CaptionPlacement.SPLIT_SCREEN,
                audioSource = source))
            assertTrue(split.canStart)
            assertFalse(split.overlayPermissionRequired)
            assertFalse(split.setupState().overlayPermissionNeeded)
            assertFalse(split.setupState().overlayPermissionRequired)
            assertEquals(2, split.setupState().totalSteps)
            assertEquals(2, split.setupState().completedSteps)
            assertEquals(0, split.setupState().remainingSteps)
            assertFalse(split.copy(micPermissionGranted = false).canStart)
            assertFalse(split.copy(cloudRelayAvailable = false).canStart)
        }
    }

    @Test fun popupRetainsAllThreeRequirements() {
        assertFalse(ready.canStart)
        assertTrue(ready.overlayPermissionRequired)
        assertTrue(ready.setupState().overlayPermissionRequired)
        assertEquals(3, ready.setupState().totalSteps)
        assertEquals(2, ready.setupState().completedSteps)
        assertEquals(SetupStep.OVERLAY_PERMISSION, ready.setupState().nextStep)
    }

    @Test fun splitChecklistNeverCountsAnUnneededOverlayStepAsCompleted() {
        val state = ready.copy(settings = ready.settings.copy(captionPlacement = CaptionPlacement.SPLIT_SCREEN),
            micPermissionGranted = false, cloudRelayAvailable = false)
        assertEquals(0, state.setupState().completedSteps)
        assertEquals(2, state.setupState().remainingSteps)
        assertEquals(SetupStep.CLOUD_RELAY, state.setupState().nextStep)
        assertEquals(SetupStep.CLOUD_RELAY, state.copy(micPermissionGranted = true).setupState().nextStep)
        val configured = state.copy(cloudRelayAvailable = true)
        assertEquals(SetupStep.AUDIO_PERMISSION, configured.setupState().nextStep)
        assertEquals(1, configured.setupState().completedSteps)
        assertEquals(1, configured.setupState().remainingSteps)
    }

    @Test fun placementSelectionIsGuardedForRunningAndStoppingSessions() {
        assertTrue(ready.placementSelectionEnabled)
        for (runtime in listOf(CaptionRuntimeState(running = true), CaptionRuntimeState(stopping = true))) {
            assertFalse(ready.copy(runtime = runtime).placementSelectionEnabled)
        }
    }
}
