package com.charles.livecaptionn.ui

import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeActionStateTest {
    private val ready = MainUiState(
        micPermissionGranted = true,
        overlayPermissionGranted = true,
        cloudRelayAvailable = true
    )

    @Test fun missingPermissionOpensPreparationBeforeAnyStart() {
        val popup = ready.copy(overlayPermissionGranted = false).homeAction(false)
        assertEquals(HomeActionKind.OVERLAY_PERMISSION, popup.kind)
        assertTrue(popup.opensPreparation)
        assertTrue(popup.enabled)
        val denied = ready.copy(micPermissionGranted = false)
        val action = denied.homeAction(false, denied.setupState(audioPermissionSettingsRequired = true))
        assertEquals(HomeActionKind.AUDIO_PERMISSION, action.kind)
        assertTrue(action.opensPreparation)
        assertEquals("앱 설정에서 마이크 허용", action.label)
    }

    @Test fun firstLaunchOffersTheNextPermissionInThePrimaryAction() {
        val action = MainUiState(cloudRelayAvailable = true).homeAction(startPending = false)
        assertEquals("음성 캡처 권한 허용", action.label)
        assertTrue(action.opensPreparation)
        assertEquals("자막 시작", action.homeLabel)
        assertFalse(ready.homeAction(false).opensPreparation)
        assertFalse(ready.homeAction(true).opensPreparation)
        assertEquals("요청 취소", ready.homeAction(true).homeLabel)
        assertTrue(action.enabled)
    }

    @Test fun manualReconnectIsOnlyOfferedForEndedOnlineTransportFailures() {
        val cloud = ready.copy(runtime = CaptionRuntimeState(lastError = "연결이 끊겼습니다. (OA-05)"))
        for (code in listOf("OA-05", "OA-06", "OA-07")) {
            val ended = cloud.copy(runtime = cloud.runtime.copy(lastError = "연결이 끊겼습니다. ($code)"))
            assertTrue(ended.canReconnect)
            assertEquals("다시 연결", ended.homeAction(false).homeLabel)
            assertFalse(ended.copy(micPermissionGranted = false).canReconnect)
            assertFalse(ended.copy(cloudRelayAvailable = false).canReconnect)
            assertFalse(ended.copy(runtime = ended.runtime.copy(stopping = true)).canReconnect)
        }
        assertEquals("자막 시작", cloud.copy(runtime = cloud.runtime.copy(lastError = "(OA-02)")).homeAction(false).homeLabel)
        assertEquals(HomeActionKind.STOP, cloud.copy(runtime = cloud.runtime.copy(running = true)).homeAction(false).kind)
        assertEquals(HomeActionKind.STOP, cloud.homeAction(true).kind)
    }

    @Test fun aSinglePrimaryActionWorksForEveryPlacement() {
        val popup = ready.homeAction(startPending = false)
        assertEquals(HomeActionKind.START, popup.kind)
        assertEquals("자막 시작", popup.label)
        assertTrue(popup.enabled)
        val split = ready.copy(settings = ready.settings.copy(
            captionPlacement = CaptionPlacement.SPLIT_SCREEN
        )).homeAction(startPending = false)
        assertEquals("자막 시작", split.label)
        val bubble = ready.copy(settings = ready.settings.copy(
            captionPlacement = CaptionPlacement.BUBBLE
        )).homeAction(startPending = false)
        assertEquals("자막 시작", bubble.label)
    }

    @Test fun pendingStartUsesCancelEvenIfTheRelayIsReady() {
        val action = ready.homeAction(startPending = true)
        assertEquals(HomeActionKind.STOP, action.kind)
        assertEquals("요청 취소", action.label)
        assertTrue(action.enabled)
    }

    @Test fun runningAndStoppingPreferStopOverAnotherStart() {
        val active = ready.copy(runtime = CaptionRuntimeState(running = true)).homeAction(false)
        assertEquals(HomeActionKind.STOP, active.kind)
        assertEquals("번역 중지", active.label)
        assertTrue(active.enabled)
        val transcript = ready.copy(runtime = CaptionRuntimeState(
            running = true, captionTask = CaptionTask.TRANSCRIBE
        )).homeAction(false)
        assertEquals(HomeActionKind.STOP, transcript.kind)
        assertEquals("자막 중지", transcript.label)
        val stopping = ready.copy(runtime = CaptionRuntimeState(
            running = true, stopping = true
        )).homeAction(false)
        assertEquals(HomeActionKind.STOP, stopping.kind)
        assertEquals("종료 중", stopping.label)
        assertFalse(stopping.enabled)
    }

    @Test fun restartLanguagePreservesRestartActionWithoutExtraSession() {
        val action = ready.copy(runtime = CaptionRuntimeState(
            restartLanguageCode = "ja"
        )).homeAction(false)
        assertEquals(HomeActionKind.START, action.kind)
        assertEquals("번역 다시 시작", action.label)
    }

    @Test fun revokedPermissionOffersRecoveryWithoutChangingStoredSettings() {
        val original = ready.settings
        val action = ready.copy(micPermissionGranted = false).homeAction(false)
        assertEquals("음성 캡처 권한 허용", action.label)
        assertEquals(original, ready.settings)
    }

    @Test fun unconfiguredRelayBlocksBeforePermissionsAndAfterTheyAreGranted() {
        for (state in listOf(MainUiState(), ready.copy(cloudRelayAvailable = false))) {
            val action = state.homeAction(false)
            assertEquals(HomeActionKind.BLOCKED, action.kind)
            assertFalse(action.enabled)
            assertTrue(action.opensPreparation)
            assertEquals("온라인 자막 이용 불가", action.label)
            assertFalse(state.canStart)
            assertFalse(state.setupState().isComplete)
            assertEquals(SetupStep.CLOUD_RELAY, state.setupState().nextStep)
        }
    }

    @Test fun relayUnavailableNeverPreventsStoppingAnExistingRequestOrCapture() {
        val unavailable = ready.copy(cloudRelayAvailable = false)
        val pending = unavailable.homeAction(startPending = true)
        val active = unavailable.copy(runtime = CaptionRuntimeState(running = true)).homeAction(false)
        for (action in listOf(pending, active)) {
            assertEquals(HomeActionKind.STOP, action.kind)
            assertTrue(action.enabled)
            assertFalse(action.opensPreparation)
        }
    }
}
