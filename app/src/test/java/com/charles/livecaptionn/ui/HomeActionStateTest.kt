package com.charles.livecaptionn.ui

import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.translation.ModelSetupStage
import com.charles.livecaptionn.translation.TranslationModelState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeActionStateTest {
    private val ready = MainUiState(
        settings = CaptionSettings(processingEngine = CaptionProcessingEngine.OFFLINE),
        micPermissionGranted = true,
        overlayPermissionGranted = true,
        translationModel = TranslationModelState("auto", ModelSetupStage.READY)
    )

    @Test fun startNeverDownloadsOrRequestsOverlayWithoutShowingTheStepFirst() {
        val download = ready.copy(translationModel = TranslationModelState("auto", ModelSetupStage.NOT_DOWNLOADED))
        assertTrue(download.homeAction(false).opensPreparation)
        assertTrue(ready.copy(overlayPermissionGranted = false).homeAction(false).opensPreparation)
        val offlineOnly = ready.copy(settings = ready.settings.copy(processingEngine = CaptionProcessingEngine.OPENAI))
        assertTrue(offlineOnly.homeAction(false).opensPreparation)
        assertFalse(offlineOnly.homeAction(false).enabled)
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
        val cloud = ready.copy(settings = ready.settings.copy(processingEngine = CaptionProcessingEngine.OPENAI),
            cloudRelayAvailable = true, runtime = CaptionRuntimeState(
                processingEngine = CaptionProcessingEngine.OPENAI, lastError = "연결이 끊겼습니다. (OA-05)"))
        for (code in listOf("OA-05", "OA-06", "OA-07")) {
            val ended = cloud.copy(runtime = cloud.runtime.copy(lastError = "연결이 끊겼습니다. ($code)"))
            assertEquals("다시 연결", ended.homeAction(false).homeLabel)
        }
        assertEquals("자막 시작", cloud.copy(runtime = cloud.runtime.copy(lastError = "(OA-02)")).homeAction(false).homeLabel)
        assertEquals("자막 시작", cloud.copy(settings = ready.settings).homeAction(false).homeLabel)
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

    @Test fun pendingStartUsesCancelEvenIfTheModelIsReady() {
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

    @Test fun unconfiguredRelayBlocksBeforePermissionAndCannotFallBackToALegacyKey() {
        val online = MainUiState(settings = ready.settings.copy(processingEngine = CaptionProcessingEngine.OPENAI))
        val action = online.homeAction(false)
        assertEquals(HomeActionKind.BLOCKED, action.kind)
        assertFalse(action.enabled)
        assertEquals("온라인 자막 이용 불가", action.label)
        val migrated = online.copy(hasOpenAiApiKey = true, micPermissionGranted = true,
            overlayPermissionGranted = true)
        assertFalse(migrated.canStart)
        assertFalse(migrated.setupState().isComplete)
        assertEquals(HomeActionKind.BLOCKED, migrated.homeAction(false).kind)
    }

    @Test fun explicitPersonalModeNeverFallsBackAndStillNeedsCapturePermissions() {
        val direct = MainUiState(usesPersonalKey = true, hasOpenAiApiKey = true,
            micPermissionGranted = true, overlayPermissionGranted = true)
        assertEquals(HomeActionKind.START, direct.homeAction(false).kind)
        assertTrue(direct.setupState().isComplete)
        assertFalse(direct.copy(micPermissionGranted = false).canStart)
        assertFalse(direct.copy(overlayPermissionGranted = false).canStart)
        assertFalse(direct.copy(hasOpenAiApiKey = false, cloudRelayAvailable = true).canStart)
        assertFalse(direct.copy(usesPersonalKey = false).canStart)
    }

    @Test fun changingCredentialsBlocksOnlyOnlineStart() {
        val deleting = ready.copy(hasOpenAiApiKey = true, openAiKeyBusy = true)
        assertEquals(HomeActionKind.START, deleting.homeAction(false).kind)
        val cloud = deleting.copy(settings = ready.settings.copy(processingEngine = CaptionProcessingEngine.OPENAI),
            cloudRelayAvailable = true)
        assertEquals(HomeActionKind.BLOCKED, cloud.homeAction(false).kind)
    }

    @Test fun verifiedDownloadInProgressCanBePausedFromThePrimaryAction() {
        val action = ready.copy(translationModel = TranslationModelState(
            stage = ModelSetupStage.DOWNLOADING, totalBytes = 100, downloadedBytes = 25
        )).homeAction(false)
        assertEquals("다운로드 일시 중지", action.label)
        assertTrue(action.enabled)
    }
}
