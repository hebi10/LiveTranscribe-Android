package com.charles.livecaptionn.ui

import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.translation.ModelSetupStage
import com.charles.livecaptionn.translation.TranslationModelState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeActionStateTest {
    private val ready = MainUiState(
        micPermissionGranted = true,
        overlayPermissionGranted = true,
        translationModel = TranslationModelState("auto", ModelSetupStage.READY)
    )

    @Test fun firstLaunchOffersTheNextPermissionInThePrimaryAction() {
        val action = MainUiState().homeAction(startPending = false)
        assertEquals("음성 캡처 권한 허용", action.label)
        assertTrue(action.enabled)
    }

    @Test fun preparedPlacementNamesMatchTheStartAction() {
        val popup = ready.homeAction(startPending = false)
        assertEquals(HomeActionKind.START, popup.kind)
        assertEquals("팝업 자막 시작", popup.label)
        assertTrue(popup.enabled)
        val split = ready.copy(settings = ready.settings.copy(
            captionPlacement = CaptionPlacement.SPLIT_SCREEN
        )).homeAction(startPending = false)
        assertEquals("분할 자막 시작", split.label)
        val bubble = ready.copy(settings = ready.settings.copy(
            captionPlacement = CaptionPlacement.BUBBLE
        )).homeAction(startPending = false)
        assertEquals("버블 자막 시작", bubble.label)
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
        assertTrue(action.enabled)
        assertEquals(original, ready.settings)
    }

    @Test fun missingOpenAiKeyOffersRegistrationBeforeCapturePermissions() {
        val ui = MainUiState(settings = ready.settings.copy(processingEngine = CaptionProcessingEngine.OPENAI))
        val action = ui.homeAction(false)
        assertEquals("API 키 등록", action.label)
        assertTrue(action.enabled)
    }

    @Test fun verifiedDownloadInProgressCanBePausedFromThePrimaryAction() {
        val action = ready.copy(translationModel = TranslationModelState(
            stage = ModelSetupStage.DOWNLOADING, totalBytes = 100, downloadedBytes = 25
        )).homeAction(false)
        assertEquals("다운로드 일시 중지", action.label)
        assertTrue(action.enabled)
    }
}
