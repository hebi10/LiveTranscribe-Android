package com.charles.livecaptionn.ui

import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeActionStateTest {
    private val ready = MainUiState(
        micPermissionGranted = true,
        overlayPermissionGranted = true,
        signedIn = true, accountReady = true
    )

    @Test fun firstLaunchOffersTheNextPermissionInThePrimaryAction() {
        val action = MainUiState(signedIn = true, accountReady = true).homeAction(startPending = false)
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

    @Test fun pendingStartUsesCancelEvenIfAccountReady() {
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

    @Test fun unavailableServiceNeverPromisesLoginOrTopUpWillStartTranslation() {
        for (signedIn in listOf(false, true)) {
            val state = ready.copy(onlinePending = true, signedIn = signedIn, balanceSeconds = 0)
            val action = state.homeAction(false)
            assertEquals("온라인 번역 준비 중", action.label)
            assertFalse(state.canStart)
            assertFalse(action.enabled)
            assertFalse(state.setupState().accountReady)
        }
    }

    @Test fun loginAndVerifiedBalanceAreRequired() {
        val signedOut = MainUiState().homeAction(false)
        assertFalse(signedOut.enabled)
        assertTrue(signedOut.label.contains("로그인"))
        val empty = ready.copy(accountReady = false, balanceSeconds = 0L).homeAction(false)
        assertFalse(empty.enabled)
        assertTrue(empty.label.contains("충전"))
    }
}
