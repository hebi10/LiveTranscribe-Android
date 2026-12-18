package com.charles.livecaptionn.ui

import com.charles.livecaptionn.ui.*
import com.charles.livecaptionn.settings.*
import com.charles.livecaptionn.service.CaptionRuntimeState
import org.junit.Assert.*
import org.junit.Test

class SetupPresentationTest {
    @Test fun explainsPermissionRecoveryWithNoModelStep() {
        val state = MainSetupState(audioPermissionAction = AudioPermissionAction.OPEN_SETTINGS)
        assertTrue(state.audioPermissionGuidance().contains("설정"))
        assertTrue(state.overlayPermissionGuidance().contains("분할"))
    }
}
