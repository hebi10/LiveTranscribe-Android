package com.charles.livecaptionn.ui

import com.charles.livecaptionn.ui.*
import com.charles.livecaptionn.settings.*
import com.charles.livecaptionn.service.CaptionRuntimeState
import org.junit.Assert.*
import org.junit.Test

class SetupChecklistVisibilityTest {
    @Test fun collapsedChecklistShowsOnlyTheNextStep() {
        val state = MainSetupState(isVisible = true, overlayPermissionRequired = false,
            audioPermissionAction = AudioPermissionAction.REQUEST)
        assertEquals(listOf(SetupStep.ACCOUNT), state.visibleChecklistSteps(false))
        assertEquals(listOf(SetupStep.ACCOUNT, SetupStep.AUDIO_PERMISSION), state.visibleChecklistSteps(true))
        val ready = state.copy(accountReady = true, audioPermissionAction = AudioPermissionAction.GRANTED)
        assertTrue(ready.visibleChecklistSteps(false).isEmpty())
        assertEquals(2, ready.visibleChecklistSteps(true).size)
    }
}
