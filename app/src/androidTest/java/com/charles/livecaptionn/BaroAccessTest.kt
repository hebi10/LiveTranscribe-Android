package com.charles.livecaptionn

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.comic.ComicSession
import com.charles.livecaptionn.monetization.TimeWallet
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** No microphone, screen sharing, account selection or purchasing takes place. */
@RunWith(AndroidJUnit4::class)
class BaroAccessTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun capture(name: String) {
        val run = InstrumentationRegistry.getInstrumentation()
        check(run.targetContext.packageName == "com.hebi.livetranslate.debug")
        compose.waitForIdle()
        run.waitForIdleSync()
        run.uiAutomation.waitForIdle(400, 5000)
        val screenshot = checkNotNull(run.uiAutomation.takeScreenshot())
        try {
            File(run.targetContext.getExternalFilesDir(null), "baro-$name.png").outputStream().use {
                check(screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { screenshot.recycle() }
    }

    @Test fun openGuideAndAccountWithoutCapture() {
        compose.onNodeWithText("바로번역").assertIsDisplayed()
        compose.onNodeWithContentDescription("사용 방법").performClick()
        compose.onNodeWithText("영상에 한국어 자막 띄우기").assertIsDisplayed()
        capture("guide")
        compose.onNodeWithText("이미지 번역 열기").performScrollTo().performClick()
        compose.onNodeWithText("이미지 번역").assertIsSelected()
        if (TimeWallet.enabled) {
            assertFalse(TimeWallet.state.value.signedIn)
            val login = "Google 로그인 · 첫 로그인 10분 무료"
            compose.onNodeWithText(login).performClick()
            compose.onNodeWithText("첫 로그인 시 무료 10분").assertIsDisplayed()
            compose.onNodeWithText("Google 계정으로 로그인").assertIsEnabled()
            compose.onNodeWithText("시간 충전").assertDoesNotExist()
            capture("login")
            compose.onNodeWithContentDescription("뒤로 가기").performClick()
            compose.onNodeWithText("화면 번역").performClick()
            compose.onNodeWithText(login).assertIsDisplayed()
            compose.onNodeWithText("영상 번역").performClick()
            compose.onNodeWithText(login).performClick()
            compose.onNodeWithText("Google 계정으로 로그인").assertIsEnabled()
            compose.onNodeWithContentDescription("뒤로 가기").performClick()
            compose.onNodeWithContentDescription("설정").performClick()
            compose.onNodeWithText("내 시간").performScrollTo().performClick()
            compose.onNodeWithContentDescription("뒤로 가기").performClick()
            compose.onNodeWithText("사용 방법").performScrollTo().assertIsDisplayed()
        } else {
            compose.onNodeWithText("이미지 선택").assertIsDisplayed()
            compose.onNodeWithContentDescription("사용 방법").performClick()
            compose.onNodeWithText("화면 번역 열기").performScrollTo().performClick()
            compose.onNodeWithText("화면 번역").assertIsSelected()
            compose.onNodeWithText("영상 번역").performClick()
            compose.onNodeWithText("자막 시작").assertIsDisplayed()
            compose.onNodeWithText("예문 미리 보기").performScrollTo().performClick()
            compose.onNodeWithText("분할").performScrollTo().performClick()
            compose.onNodeWithText("이제 산을 넘어갑니다.").performScrollTo().assertIsDisplayed()
            capture("split")
        }
        assertFalse(ComicSession.active)
        assertTrue(!(compose.activity.application as LiveCaptionApp).container.runtimeStore.state.value.running)
    }
}
