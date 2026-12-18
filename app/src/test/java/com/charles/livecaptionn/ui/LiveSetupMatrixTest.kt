package com.charles.livecaptionn.ui

import com.charles.livecaptionn.ui.*
import com.charles.livecaptionn.settings.*
import com.charles.livecaptionn.service.CaptionRuntimeState
import org.junit.Assert.*
import org.junit.Test

class LiveSetupMatrixTest {
    @Test fun everyInputTaskAndPlacementRequiresAccountAndExpectedPermissions() {
        for (audio in AudioSource.entries) for (task in CaptionTask.entries) {
            for (placement in CaptionPlacement.entries) {
                val settings = CaptionSettings(audioSource = audio, task = task, captionPlacement = placement)
                val empty = MainUiState(settings = settings)
                assertEquals(SetupStep.ACCOUNT, empty.setupState().nextStep)
                val funded = empty.copy(signedIn = true, accountReady = true)
                assertEquals(SetupStep.AUDIO_PERMISSION, funded.setupState().nextStep)
                val mic = funded.copy(micPermissionGranted = true)
                assertEquals(placement == CaptionPlacement.SPLIT_SCREEN, mic.canStart)
                assertTrue(mic.copy(overlayPermissionGranted = true).canStart)
                assertFalse(mic.setupState(startPending = true).isVisible)
            }
        }
    }
}
