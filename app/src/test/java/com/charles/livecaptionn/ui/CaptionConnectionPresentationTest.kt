package com.charles.livecaptionn.ui

import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.speech.cloudErrorMessage
import org.junit.Assert.*
import org.junit.Test

class CaptionConnectionPresentationTest {
    @Test fun onlyTheConfiguredRelayEnablesOnlineCaptions() {
        val state = MainUiState(micPermissionGranted = true, overlayPermissionGranted = true)
        assertFalse(state.onlineAvailable)
        assertFalse(state.canStart)
        assertEquals(HomeActionKind.BLOCKED, state.homeAction(false).kind)
        val configured = state.copy(cloudRelayAvailable = true)
        assertTrue(configured.onlineAvailable)
        assertTrue(configured.canStart)
        assertEquals(HomeActionKind.START, configured.homeAction(false).kind)
    }

    @Test fun unavailableRelayDoesNotSuggestInstallChecksOrAnotherProvider() {
        val notice = onlineUnavailableMessage()
        assertTrue(notice.isNotBlank())
        for (term in listOf("Play", "플레이", "개인 키", "API 키", "오프라인", "다운로드")) {
            assertFalse(notice.contains(term))
        }
    }

    @Test fun onlineDetailsDoNotGetASecondCaptionCodeEvenBeforeTheServiceStarts() {
        for (code in listOf("auth", "quota", "config", "upstream", "connection", "server", "backpressure")) {
            val message = cloudErrorMessage(code)
            assertTrue(message.contains("(OA-"))
            assertNull(MainUiState().captionErrorCode(message))
            assertNull(MainUiState(cloudRelayAvailable = true).captionErrorCode(message))
        }
    }

    @Test fun startupErrorsUseOneOnlineCodeForEitherAudioSource() {
        val initial = MainUiState()
        for (source in AudioSource.entries) {
            val state = initial.copy(settings = initial.settings.copy(audioSource = source))
            assertEquals("CAP-03", state.captionErrorCode("음성 캡처 오류"))
            assertNull(state.captionErrorCode("연결이 끊겼습니다. (OA-05)"))
        }
    }
}
