package com.charles.livecaptionn

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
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
        for (word in listOf("무료", "비용", "운영자", "과금", "중계 서버")) {
            compose.onNodeWithText(word, substring = true).assertDoesNotExist()
        }
        for (text in listOf("온라인 자막 서비스를 거쳐 OpenAI", "Google Play Integrity", "임시 설치 식별자")) {
            compose.onNodeWithText(text, substring = true).performScrollTo().assertIsDisplayed()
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

    @Test fun microphoneConsentAppliesToOnlyOneRequestedTranscription() {
        showConsent(AudioSource.MIC, CaptionTask.TRANSCRIBE)
        compose.onNodeWithText("말한 언어 그대로", substring = true).assertExists()
        compose.onNodeWithText("다른 앱의 소리", substring = true).assertDoesNotExist()
        compose.onNodeWithText("동의하고 시작").performClick()
        assertTrue(gate.takeCloudConsent())
        assertFalse(gate.takeCloudConsent())
    }
}
