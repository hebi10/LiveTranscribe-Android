package com.charles.livecaptionn

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.ui.CaptionStartGate
import com.charles.livecaptionn.ui.MainUiState
import com.charles.livecaptionn.ui.OnlineConnectionSettings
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

    @Test fun inputRequiresAValidShapeAndExplicitSaveEvenWithoutARelay() {
        var saved = false
        val sample = "s" + "k-" + "fixture".repeat(4)
        compose.setContent {
            CaptionFrameTheme(darkTheme = false) {
                androidx.compose.foundation.layout.Column {
                    OnlineConnectionSettings(MainUiState(), enabled = true,
                        configure = { personal, value -> saved = personal && value == sample }, remove = {})
                }
            }
        }
        compose.onNodeWithText("개인 API 키 입력").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("invalid")
        compose.onNodeWithText("저장하고 사용").assertIsNotEnabled()
        compose.onNodeWithText("취소").performClick()
        compose.onNodeWithText("개인 API 키 입력").performClick()
        compose.onNode(hasSetTextAction()).performTextInput(sample)
        assertFalse(saved)
        compose.onNodeWithText("저장하고 사용").performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertTrue(saved)
    }

    @Test fun sharedSettingsLimitPlayToComicsAndLeaveTheSavedKeyUnselected() {
        var selected = false
        compose.setContent {
            CaptionFrameTheme(darkTheme = false) {
                androidx.compose.foundation.layout.Column {
                    OnlineConnectionSettings(MainUiState(cloudRelayAvailable = true, hasOpenAiApiKey = true),
                        enabled = true, configure = { personal, key -> selected = personal && key == null }, remove = {})
                }
            }
        }
        compose.onNodeWithText("만화 번역에만 Google Play 인증", substring = true).assertIsDisplayed()
        assertFalse(selected)
        compose.onNodeWithText("저장된 개인 키 사용").performClick()
        assertTrue(selected)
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
        for (word in listOf("Google Play", "개인 API 키", "무료", "비용", "운영자", "과금", "중계 서버")) {
            compose.onNodeWithText(word, substring = true).assertDoesNotExist()
        }
        for (text in listOf("온라인 자막 서비스를 거쳐 OpenAI", "임시 설치 식별자", "사용료", "전송을 멈춥니다")) {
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

    @Test fun personalVideoConsentNamesTheRecipientAndChargesWithoutPlayOrRelayIdentifiers() {
        assertTrue(gate.begin())
        assertTrue(gate.awaitCloudConsent(true))
        compose.setContent {
            CaptionFrameTheme(darkTheme = false) {
                OpenAiStartConsent(AudioSource.SYSTEM, CaptionTask.TRANSLATE, personalKey = gate.personalKey,
                    onAccept = { gate.acceptCloudConsent() }, onDismiss = gate::cancel)
            }
        }
        for (word in listOf("OpenAI에 직접", "사용료", "다른 앱의 소리")) {
            compose.onNodeWithText(word, substring = true).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText("Google Play", substring = true).assertDoesNotExist()
        compose.onNodeWithText("설치 식별자", substring = true).assertDoesNotExist()
        compose.onNodeWithText("동의하고 시작").performClick()
        assertTrue(gate.takeCloudConsent(true))
        assertFalse(gate.takeCloudConsent(true))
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
