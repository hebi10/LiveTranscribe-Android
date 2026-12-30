package com.charles.livecaptionn.ui

import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.speech.RecognitionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainSetupStateTest {
    private val ready = MainUiState(
        micPermissionGranted = true,
        overlayPermissionGranted = true,
        cloudRelayAvailable = true
    )

    @Test fun firstRunShowsPermissionsOnlyWhenRelayIsAvailable() {
        val state = MainUiState(cloudRelayAvailable = true)
        val setup = state.setupState()
        assertTrue(setup.isVisible)
        assertEquals(AudioPermissionAction.REQUEST, setup.audioPermissionAction)
        assertTrue(setup.overlayPermissionNeeded)
        assertFalse(state.canStart)
        assertEquals(SetupStep.AUDIO_PERMISSION, setup.nextStep)
        assertEquals(SetupStep.CLOUD_RELAY, state.copy(cloudRelayAvailable = false).setupState().nextStep)
    }

    @Test fun checklistCountsCompletedStepsAndPointsToTheNextMissingRequirement() {
        val firstRun = MainUiState(cloudRelayAvailable = true)
        val first = firstRun.setupState()
        assertEquals(1, first.completedSteps)
        assertEquals(2, first.remainingSteps)
        assertEquals(SetupStep.AUDIO_PERMISSION, first.nextStep)

        val audioAllowed = firstRun.copy(micPermissionGranted = true).setupState()
        assertEquals(2, audioAllowed.completedSteps)
        assertEquals(1, audioAllowed.remainingSteps)
        assertEquals(SetupStep.OVERLAY_PERMISSION, audioAllowed.nextStep)

        val complete = ready.setupState()
        assertEquals(3, complete.completedSteps)
        assertEquals(0, complete.remainingSteps)
        assertTrue(complete.isComplete)
        assertNull(complete.nextStep)
    }

    @Test fun losingRelayAvailabilityBlocksCaptureWithoutRevokingPermissions() {
        val disconnected = ready.copy(cloudRelayAvailable = false)
        val setup = disconnected.setupState()
        assertFalse(disconnected.canStart)
        assertFalse(setup.isComplete)
        assertEquals(SetupStep.CLOUD_RELAY, setup.nextStep)
        assertEquals(2, setup.completedSteps)
        assertEquals(1, setup.remainingSteps)
        assertEquals(AudioPermissionAction.GRANTED, setup.audioPermissionAction)
        assertFalse(setup.overlayPermissionNeeded)
        assertTrue(disconnected.copy(cloudRelayAvailable = true).canStart)
    }

    @Test fun blockedAudioPermissionDirectsTheUserToAppSettings() {
        val setup = ready.copy(micPermissionGranted = false)
            .setupState(audioPermissionSettingsRequired = true)
        assertEquals(2, setup.completedSteps)
        assertEquals(1, setup.remainingSteps)
        assertEquals(AudioPermissionAction.OPEN_SETTINGS, setup.audioPermissionAction)
        assertFalse(setup.overlayPermissionNeeded)
        assertEquals(SetupStep.AUDIO_PERMISSION, setup.nextStep)
    }

    @Test fun grantedPermissionsRemainCompleteEvenIfAnOldSettingsFlagRemains() {
        val setup = ready.setupState(audioPermissionSettingsRequired = true)
        assertTrue(setup.isVisible)
        assertEquals(AudioPermissionAction.GRANTED, setup.audioPermissionAction)
        assertFalse(setup.overlayPermissionNeeded)
        assertTrue(setup.isComplete)
        assertNull(setup.nextStep)
        assertEquals(3, setup.visibleChecklistSteps(showAll = true).size)
    }

    @Test fun pendingStartHidesSetupActionsUntilTheRequestFinishes() {
        val setup = MainUiState().setupState(startPending = true)
        assertFalse(setup.isVisible)
        assertNull(setup.nextStep)
        assertTrue(setup.visibleChecklistSteps(showAll = true).isEmpty())
    }

    @Test fun activePausedAndStoppingSessionsHideSetupActions() {
        for (runtime in listOf(
            CaptionRuntimeState(running = true),
            CaptionRuntimeState(running = true, paused = true),
            CaptionRuntimeState(stopping = true)
        )) {
            val setup = MainUiState(runtime = runtime).setupState()
            assertFalse(setup.isVisible)
            assertNull(setup.nextStep)
            assertTrue(setup.visibleChecklistSteps(showAll = true).isEmpty())
        }
    }

    @Test fun runtimeFailureDoesNotHideTheSetupActionNeededToRecover() {
        val setup = ready.copy(
            runtime = CaptionRuntimeState(status = RecognitionStatus.ERROR, lastError = "음성 권한 필요"),
            micPermissionGranted = false
        ).setupState()

        assertTrue(setup.isVisible)
        assertEquals(AudioPermissionAction.REQUEST, setup.audioPermissionAction)
    }

    @Test fun bothTasksRequireTheSameRelayAndPermissionsAfterALanguageChange() {
        for (task in CaptionTask.entries) {
            for (language in listOf("auto", "en", "ja")) {
                val configured = ready.copy(settings = ready.settings.copy(
                    task = task, sourceLanguageCode = language
                ))
                assertTrue(configured.canStart)
                assertTrue(configured.setupState().isComplete)
                assertEquals(SetupStep.CLOUD_RELAY,
                    configured.copy(cloudRelayAvailable = false).setupState().nextStep)
                assertFalse(configured.copy(micPermissionGranted = false).canStart)
                assertFalse(configured.copy(overlayPermissionGranted = false).canStart)
                assertTrue(configured.copy(overlayPermissionGranted = false,
                    settings = configured.settings.copy(captionPlacement = CaptionPlacement.SPLIT_SCREEN)).canStart)
            }
        }
    }
}
