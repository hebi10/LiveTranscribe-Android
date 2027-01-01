package com.charles.livecaptionn

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.ui.CaptionStartGate
import com.charles.livecaptionn.ui.OpenAiStartConsent
import com.charles.livecaptionn.ui.theme.CaptionFrameTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises consent without acquiring any capture permission or opening a network session. */
@RunWith(AndroidJUnit4::class)
class FreeRelayConsentTest {
    @get:Rule val compose = createComposeRule()
    private val gate = CaptionStartGate()

    @Test fun emulatorCanPrepareTheRelayWithoutPlay() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as LiveCaptionApp
        assertTrue(app.container.cloudCaptionClient.isAvailable)
    }

    private fun showConsent(source: AudioSource, task: CaptionTask) {
        assertTrue(gate.begin())
        assertTrue(gate.awaitCloudConsent())
        compose.setContent {
            CaptionFrameTheme(darkTheme = false) {
                OpenAiStartConsent(source, task,
                    onAccept = { gate.acceptCloudConsent() }, onDismiss = gate::cancel)
            }
        }
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        for (word in listOf("Google Play", "API 키", "오프라인", "모델 다운로드", "OpenAI에 직접")) {
            compose.onNodeWithText(word, substring = true).assertDoesNotExist()
        }
        for (text in listOf("온라인 자막 서비스를 거쳐 OpenAI", "임시 설치 식별자")) {
            compose.onNodeWithText(text, substring = true).performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun meteredVideoExplainsTheHoldAndFirstResultBeforeConsent() {
        compose.setContent {
            CaptionFrameTheme(darkTheme = true) {
                OpenAiStartConsent(AudioSource.SYSTEM, CaptionTask.TRANSLATE,
                    onAccept = {}, onDismiss = {}, metered = true)
            }
        }
        for (fragment in listOf("첫 자막", "대기 중 처리한 음성", "차감하지 않습니다", "일시정지 중에는 차감하지 않습니다")) {
            compose.onNodeWithText(fragment, substring = true).performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun systemAudioDisclosesOtherAppsAndCancelNeverGrantsConsent() {
        showConsent(AudioSource.SYSTEM, CaptionTask.TRANSLATE)
        compose.onNodeWithText("한국어 자막", substring = true).assertExists()
        compose.onNodeWithText("다른 앱의 소리", substring = true).assertExists()
        compose.onNodeWithText("취소").performClick()
        assertFalse(gate.busy)
        assertFalse(gate.takeCloudConsent())
    }

    @Test fun aVisibleConsentDialogCannotGrantAccessBeforeApproval() {
        showConsent(AudioSource.MIC, CaptionTask.TRANSLATE)
        assertTrue(gate.busy)
        assertFalse(gate.takeCloudConsent())
        compose.onNodeWithText("취소").performClick()
        assertFalse(gate.busy)
    }

    @Test fun systemAudioConsentExpiresAfterUseAndCannotSurviveRecreation() {
        showConsent(AudioSource.SYSTEM, CaptionTask.TRANSLATE)
        compose.onNodeWithText("동의하고 시작").performClick()
        assertFalse(CaptionStartGate(gate.savedStage).takeCloudConsent())
        assertTrue(gate.takeCloudConsent())
        assertFalse(gate.takeCloudConsent())
        gate.cancel()
        assertTrue(gate.begin())
        assertFalse(gate.takeCloudConsent())
    }

    @Test fun microphoneConsentAppliesToOnlyOneRequestedTranscription() {
        showConsent(AudioSource.MIC, CaptionTask.TRANSCRIBE)
        compose.onNodeWithText("말한 언어 그대로", substring = true).assertExists()
        compose.onNodeWithText("다른 앱의 소리", substring = true).assertDoesNotExist()
        compose.onNodeWithText("동의하고 시작").performClick()
        assertTrue(gate.takeCloudConsent())
        assertFalse(gate.takeCloudConsent())
    }
}
