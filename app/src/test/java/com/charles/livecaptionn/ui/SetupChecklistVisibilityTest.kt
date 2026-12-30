package com.charles.livecaptionn.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SetupChecklistVisibilityTest {
    @Test fun firstLaunchShowsOnlyTheRequiredAudioPermission() {
        val setup = MainSetupState(
            isVisible = true,
            cloudRelayAvailable = true,
            audioPermissionAction = AudioPermissionAction.REQUEST,
            overlayPermissionNeeded = true
        )
        assertEquals(3, setup.totalSteps)
        assertEquals(SetupStep.AUDIO_PERMISSION, setup.nextStep)
        assertEquals(listOf(SetupStep.AUDIO_PERMISSION), setup.visibleChecklistSteps(false))
        assertEquals(
            listOf(SetupStep.AUDIO_PERMISSION, SetupStep.OVERLAY_PERMISSION, SetupStep.CLOUD_RELAY),
            setup.visibleChecklistSteps(true)
        )
    }

    @Test fun splitScreenSkipsUnneededOverlayPermission() {
        val setup = MainSetupState(
            isVisible = true,
            cloudRelayAvailable = false,
            overlayPermissionRequired = false
        )
        assertEquals(2, setup.totalSteps)
        assertEquals(SetupStep.CLOUD_RELAY, setup.nextStep)
        assertEquals(listOf(SetupStep.CLOUD_RELAY), setup.visibleChecklistSteps(false))
        assertEquals(
            listOf(SetupStep.AUDIO_PERMISSION, SetupStep.CLOUD_RELAY),
            setup.visibleChecklistSteps(true)
        )
    }

    @Test fun partiallyPreparedPopupOnlyShowsTheNextNeededStep() {
        val setup = MainSetupState(
            isVisible = true,
            cloudRelayAvailable = true,
            overlayPermissionNeeded = true
        )
        assertEquals(SetupStep.OVERLAY_PERMISSION, setup.nextStep)
        assertEquals(listOf(SetupStep.OVERLAY_PERMISSION), setup.visibleChecklistSteps(false))
        assertEquals(1, setup.remainingSteps)
    }

    @Test fun completedSetupKeepsAllDetailsAvailableOnDemand() {
        val setup = MainSetupState(isVisible = true, cloudRelayAvailable = true)
        assertEquals(3, setup.completedSteps)
        assertEquals(emptyList<SetupStep>(), setup.visibleChecklistSteps(false))
        assertEquals(3, setup.visibleChecklistSteps(true).size)
        assertEquals(emptyList<SetupStep>(), setup.copy(isVisible = false).visibleChecklistSteps(true))
    }

    @Test fun missingRelayTakesPrecedenceOverAudioAndOverlayRequests() {
        val setup = MainUiState().setupState()
        assertEquals(listOf(SetupStep.CLOUD_RELAY), setup.visibleChecklistSteps(false))
        assertEquals(3, setup.remainingSteps)
    }
}
