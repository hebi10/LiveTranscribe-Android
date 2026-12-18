package com.charles.livecaptionn.ui

import com.charles.livecaptionn.ui.*
import com.charles.livecaptionn.settings.*
import com.charles.livecaptionn.service.CaptionRuntimeState
import org.junit.Assert.*
import org.junit.Test

class MainSetupStateTest {
    @Test fun deniedPermissionNeedsSettingsAndRunningSessionsHideSetup() {
        val state = MainUiState(signedIn = true, accountReady = true)
        val setup = state.setupState(audioPermissionSettingsRequired = true)
        assertEquals(AudioPermissionAction.OPEN_SETTINGS, setup.audioPermissionAction)
        assertEquals(SetupStep.AUDIO_PERMISSION, setup.nextStep)
        assertEquals(1, setup.completedSteps)
        assertFalse(state.copy(runtime = CaptionRuntimeState(running = true)).setupState().isVisible)
        assertFalse(state.copy(runtime = CaptionRuntimeState(stopping = true)).setupState().isVisible)
    }
}
