package com.charles.livecaptionn

import android.graphics.Color
import android.graphics.text.LineBreaker
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.overlay.OverlayCaptionMessage
import com.charles.livecaptionn.service.CaptionRuntimeLine
import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.speech.RecognitionStatus
import com.charles.livecaptionn.ui.CaptionReadingState
import com.charles.livecaptionn.ui.CaptionReadingView
import com.charles.livecaptionn.ui.CaptionScreen
import com.charles.livecaptionn.ui.MainUiState
import com.charles.livecaptionn.ui.theme.CaptionFrameTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic captions only; not evidence of physical-device translation. */
@RunWith(AndroidJUnit4::class)
class ReadingFocusUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun splitViewSeparatesRecoveryPauseAndSilenceAtLargeFontScale() {
        var starts = 0
        var reconnects = 0
        var dismissed = false
        val runtime = mutableStateOf(CaptionRuntimeState(
            running = true, status = RecognitionStatus.LISTENING,
            captureHint = "연결 복구 중", transcriptLines = listOf(
                CaptionRuntimeLine(1L, "", "이제 산을 넘어갑니다.", isFinal = true)
            )
        ))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                CaptionFrameTheme(darkTheme = true) {
                    CaptionScreen(
                        ui = MainUiState(runtime = runtime.value, cloudRelayAvailable = true,
                            micPermissionGranted = true, settings = CaptionSettings(
                                captionPlacement = CaptionPlacement.SPLIT_SCREEN)),
                        onPauseResume = { runtime.value = runtime.value.copy(paused = !runtime.value.paused) },
                        onStop = { runtime.value = runtime.value.copy(stopping = true) },
                        onSettings = {}, onChooseApp = {}, onSplitHelp = {},
                        onReadingFocusChange = {}, onTextSizeChange = {}, onDisplayModeChange = {},
                        onStart = { starts++ }, onAcceptLanguage = {}, onDismissLanguage = {},
                        onDismissError = { dismissed = true },
                        onReconnect = { reconnects++ },
                        modifier = Modifier.size(width = 320.dp, height = 360.dp)
                    )
                }
            }
        }
        compose.onNodeWithText("다시 연결 중").assertIsDisplayed()
        compose.onNodeWithText("재개").assertDoesNotExist()
        compose.onNodeWithContentDescription("번역 일시정지").performClick()
        compose.onNodeWithText("일시정지됨").assertIsDisplayed()
        compose.onNodeWithText("다시 연결 중").assertDoesNotExist()
        compose.onNodeWithText("재개").performClick()
        compose.onNodeWithText("다시 연결 중").assertIsDisplayed()
        compose.runOnIdle { runtime.value = runtime.value.copy(captureHint = "재생 소리 대기 중") }
        compose.onNodeWithText("재생 소리 대기 중").assertIsDisplayed()
        compose.onNodeWithText("다시 연결 중").assertDoesNotExist()
        compose.onNodeWithText("다시 연결").assertDoesNotExist()
        compose.onNodeWithText("소리 확인").assertIsDisplayed().performClick()
        compose.onNodeWithText(com.charles.livecaptionn.speech.PLAYBACK_HELP).assertIsDisplayed()
        compose.onNodeWithText("닫기").performClick()
        compose.runOnIdle { runtime.value = runtime.value.copy(
            captureHint = com.charles.livecaptionn.speech.CAPTION_RESPONSE_WAIT, transcriptLines = emptyList()) }
        compose.onNodeWithText("자막 응답 지연").assertIsDisplayed()
        compose.onNodeWithText("소리 확인").assertDoesNotExist()
        compose.onNodeWithText("다시 연결").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, reconnects)
            assertEquals(0, starts)
            runtime.value = runtime.value.copy(captureHint = null)
        }
        compose.onNodeWithText("다시 연결").assertDoesNotExist()
        compose.onNodeWithText("종료").performClick()
        compose.onNodeWithText("종료 중").assertIsDisplayed()
        compose.runOnIdle {
            runtime.value = runtime.value.copy(running = false, stopping = false, captureHint = null,
                status = RecognitionStatus.ERROR, lastError = "연결이 끊겼습니다. (OA-05)")
        }
        compose.onNodeWithText("연결 끊김").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, starts) }
        compose.onNodeWithText("다시 연결").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, starts) }
        compose.onNodeWithText("종료").performClick()
        compose.runOnIdle { assertEquals(true, dismissed) }
    }

    @Test fun shortRecentCaptionsAreCenteredAndListModeReturnsToTheStart() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val view = CaptionReadingView(context, CaptionReadingState())
            val message = OverlayCaptionMessage(1L, "Original", "확정 자막", true)
            val size = (320 * context.resources.displayMetrics.density).toInt()
            fun layout(recent: Boolean) {
                view.render(listOf(message), true, 20f, Color.WHITE, Color.LTGRAY, Color.GREEN, recent = recent)
                val exact = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
                view.measure(exact, exact)
                view.layout(0, 0, size, size)
            }
            layout(recent = true)
            val row = (view.getChildAt(0) as LinearLayout).getChildAt(0) as LinearLayout
            val translation = row.getChildAt(0) as TextView
            val source = row.getChildAt(1) as TextView
            assertTrue(kotlin.math.abs(row.top + row.bottom - size) <= 1)
            assertEquals(Gravity.CENTER_HORIZONTAL, translation.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
            assertEquals(Gravity.CENTER_HORIZONTAL, source.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
            val centeredTop = row.top
            layout(recent = false)
            assertTrue(row.top < centeredTop)
            assertEquals(Gravity.START, translation.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
        }
    }

    @Test fun focusedReadingKeepsLongTranslationAndCanRestoreOriginal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val view = CaptionReadingView(instrumentation.targetContext, CaptionReadingState())
            val full = "영상을 보면서 자막을 읽을 때에는 긴 문장의 정보가 사라지지 않아야 합니다. " +
                "시청자는 지나간 내용을 다시 확인할 수 있어야 합니다."
            val message = OverlayCaptionMessage(1L, "Original spoken text", full, true)
            view.render(listOf(message), false, 24f, Color.WHITE, Color.LTGRAY, Color.GREEN, focusReading = true)
            val row = (view.getChildAt(0) as LinearLayout).getChildAt(0) as LinearLayout
            val translated = row.getChildAt(0) as TextView
            val original = row.getChildAt(1) as TextView
            assertEquals(full, translated.text.toString())
            assertEquals(LineBreaker.BREAK_STRATEGY_BALANCED, translated.breakStrategy)
            assertEquals(View.GONE, original.visibility)

            view.render(listOf(message), true, 24f, Color.WHITE, Color.LTGRAY, Color.GREEN, focusReading = false)
            val next = (view.getChildAt(0) as LinearLayout).getChildAt(0) as LinearLayout
            assertSame(translated, next.getChildAt(0))
            assertEquals(full, translated.text.toString())
            assertEquals(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY, translated.breakStrategy)
            assertEquals(View.VISIBLE, (next.getChildAt(1) as TextView).visibility)
        }
    }

    @Test fun focusToggleWithNoCaptionsDoesNotInventHistory() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val view = CaptionReadingView(instrumentation.targetContext, CaptionReadingState())
            view.render(emptyList(), false, 18f, Color.WHITE, Color.LTGRAY, Color.GREEN, focusReading = true)
            assertEquals(0, (view.getChildAt(0) as LinearLayout).childCount)
            view.render(emptyList(), false, 18f, Color.WHITE, Color.LTGRAY, Color.GREEN, focusReading = false)
            assertEquals(0, (view.getChildAt(0) as LinearLayout).childCount)
        }
    }
}
