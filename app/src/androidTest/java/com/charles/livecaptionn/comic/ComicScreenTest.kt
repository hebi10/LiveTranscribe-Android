package com.charles.livecaptionn.comic

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.charles.livecaptionn.MainActivity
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
        compose.onNode(entry).performClick()
        compose.onNodeWithText("사용 시간을 누르면", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("일시정지 중에는 사용 시간만 멈춥니다", substring = true)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("자동").performScrollTo().assertIsSelected()
        for ((label, sample) in listOf("일본어" to "もう着くよ", "영어" to "Almost there.", "중국어" to "快到了。")) {
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.onNodeWithText(label).assertIsSelected()
            compose.onNodeWithText(sample).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText("자동").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("온라인 번역").performScrollTo().performClick()
        compose.onNodeWithText("기기 내 번역").performScrollTo().performClick()
        assertFalse(ComicSession.active)
        compose.onNodeWithContentDescription("뒤로 가기").performClick()
        compose.onNodeWithText("자막 시작").assertIsDisplayed()
        assertFalse(ComicSession.active)
    }
}
