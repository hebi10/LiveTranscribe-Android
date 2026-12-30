package com.charles.livecaptionn.comic

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.charles.livecaptionn.MainActivity
import com.charles.livecaptionn.captureTranslationUi
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComicScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun previewAndLanguageChoicesDoNotStartCaptureOrAlterAudioMode() {
        val entry = hasContentDescription("만화 번역") or hasText("만화 번역")
        compose.waitUntil(timeoutMillis = 15000L) {
            compose.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("영상 번역").assertIsSelected()
        compose.onNodeWithTag("translation-duration").performClick()
        compose.onNode(hasText("30분") and hasAnyAncestor(isDialog())).assertIsSelected()
        captureTranslationUi("duration")
        compose.onNodeWithText("3시간").performScrollTo().performClick()
        compose.waitUntil(5_000L) {
            compose.onAllNodes(hasText("3시간") and hasTestTag("translation-duration")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(entry).performClick().assertIsSelected()
        compose.onNodeWithTag("translation-duration").performClick()
        compose.onNode(hasText("3시간") and hasAnyAncestor(isDialog())).assertIsSelected()
        compose.onNodeWithText("30분").performScrollTo().performClick()
        compose.waitUntil(5_000L) {
            compose.onAllNodes(hasText("3시간")).fetchSemanticsNodes().isEmpty()
        }
        captureTranslationUi("comic")
        compose.onNodeWithText("영역 다시 읽기", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("오른쪽부터").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("왼쪽부터").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("일시정지 중에는 사용 시간만 멈춥니다", substring = true)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("자동").performScrollTo().assertIsSelected()
        for ((label, sample) in listOf("일본어" to "もう着くよ", "영어" to "Almost there.", "중국어" to "快到了。")) {
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.onNodeWithText(label).assertIsSelected()
            compose.onNodeWithText(sample).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText("자동").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("온라인 한국어 번역").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("기기 내 번역").assertDoesNotExist()
        compose.onNodeWithText("번역 모델 다운로드").assertDoesNotExist()
        compose.onNodeWithText("개인 API 키", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Google Play 인증", substring = true).assertDoesNotExist()
        assertFalse(ComicSession.active)
        compose.onNodeWithText("이미지 번역").performScrollTo().performClick()
        compose.onNodeWithText("이미지 선택").assertIsDisplayed()
        compose.onNodeWithText("기기 내 번역").assertDoesNotExist()
        compose.onNodeWithText("번역 모델 다운로드").assertDoesNotExist()
        captureTranslationUi("images")
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("이미지 선택").assertIsDisplayed()
        compose.onNodeWithText("영상 번역").performClick().assertIsSelected()
        compose.onNodeWithText("자막 시작").assertIsDisplayed()
        compose.onNode(entry).performClick()
        compose.onNodeWithText("이미지 번역").assertIsSelected()
        compose.onNodeWithText("이미지 선택").assertIsDisplayed()
        assertFalse(ComicSession.active)
    }
}
