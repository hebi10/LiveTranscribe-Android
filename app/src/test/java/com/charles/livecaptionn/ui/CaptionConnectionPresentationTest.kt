package com.charles.livecaptionn.ui

import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.speech.cloudErrorMessage
import org.junit.Assert.*
import org.junit.Test

class CaptionConnectionPresentationTest {
    private val personal = MainUiState(
        usesPersonalKey = true, hasOpenAiApiKey = true, cloudRelayAvailable = false,
        runtime = CaptionRuntimeState(processingEngine = CaptionProcessingEngine.OPENAI)
    )

    @Test fun personalCaptionsExplainDirectBillingWithOrWithoutPlay() {
        for (relay in listOf(false, true)) {
            val state = personal.copy(cloudRelayAvailable = relay)
            val notice = state.captionProcessingInfo(CaptionProcessingEngine.OPENAI)
            assertTrue(state.onlineAvailable)
            assertTrue(notice.contains("개인 API 키"))
            assertTrue(notice.contains("직접"))
            assertTrue(notice.contains("사용료"))
            assertFalse(notice.contains("Play"))
        }
    }

    @Test fun selectingAPersonalKeyDoesNotFallBackToPlayWhenTheKeyIsMissing() {
        val state = personal.copy(hasOpenAiApiKey = false, cloudRelayAvailable = true)
        assertFalse(state.onlineAvailable)
        val notice = state.captionProcessingInfo(CaptionProcessingEngine.OPENAI)
        assertTrue(notice.contains("다시 입력"))
        assertFalse(notice.contains("Play"))
    }

    @Test fun publicCaptionsNeedNoSignUpKeyOrPlayCheckAndAlwaysAskForConsent() {
        val relay = MainUiState(cloudRelayAvailable = true)
        assertTrue(relay.onlineAvailable)
        val notice = relay.captionProcessingInfo(CaptionProcessingEngine.OPENAI)
        assertTrue(notice.contains("공용"))
        assertTrue(notice.contains("가입") && notice.contains("개인 키 없이"))
        assertTrue(notice.contains("매번") && notice.contains("동의"))
        assertFalse(notice.contains("Play"))
    }

    @Test fun savedButUnselectedKeyDoesNotChangePublicOrOfflineProcessing() {
        val relay = personal.copy(usesPersonalKey = false, cloudRelayAvailable = true)
        val public = relay.captionProcessingInfo(CaptionProcessingEngine.OPENAI)
        assertTrue(public.contains("공용"))
        assertFalse(public.contains("Play"))
        assertTrue(public.contains("매번") && public.contains("동의"))
        assertTrue(public.contains("저장된 개인 키"))
        assertFalse(relay.copy(cloudRelayAvailable = false).onlineAvailable)
        val offline = personal.captionProcessingInfo(CaptionProcessingEngine.OFFLINE)
        assertTrue(offline.contains("기기"))
        assertFalse(offline.contains("Play") || offline.contains("OpenAI"))
    }

    @Test fun onlyPlayFailuresOnThePublicRouteOfferPlayRecoveryOrSavedKeySwitching() {
        val relay = personal.copy(usesPersonalKey = false, cloudRelayAvailable = true)
        for (code in listOf("app_check", "play_account", "play_device", "play_app", "play_refresh")) {
            val message = cloudErrorMessage(code)
            assertTrue(relay.isPublicPlayError(message))
            assertFalse(personal.isPublicPlayError(message))
        }
        for (code in listOf("personal_key", "connection", "permission", "quota", "server")) {
            assertFalse(relay.isPublicPlayError(cloudErrorMessage(code)))
        }
        assertFalse(relay.copy(settings = relay.settings.copy(processingEngine = CaptionProcessingEngine.OFFLINE))
            .isPublicPlayError(cloudErrorMessage("play_refresh")))
    }

    @Test fun onlineDetailsDoNotGetASecondCaptionCodeEvenBeforeTheServiceStarts() {
        val relayFailure = cloudErrorMessage("play_refresh")
        val keyFailure = cloudErrorMessage("personal_key")
        assertTrue(relayFailure.endsWith("(OA-12)"))
        assertTrue(keyFailure.endsWith("(OA-13)"))
        for (message in listOf(relayFailure, keyFailure)) {
            assertNull(personal.captionErrorCode(message))
            assertNull(MainUiState().captionErrorCode(message))
        }
        assertEquals("CAP-03", personal.captionErrorCode("온라인 자막 시작 실패"))
        val offline = MainUiState()
        assertEquals("CAP-01", offline.captionErrorCode("캡처 실패"))
        val mic = offline.copy(settings = offline.settings.copy(audioSource = AudioSource.MIC))
        assertEquals("CAP-02", mic.captionErrorCode("녹음 실패"))
    }
}
