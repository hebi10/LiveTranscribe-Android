package com.charles.livecaptionn

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.ProgressBar
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.data.SettingsRepository
import com.charles.livecaptionn.overlay.BubbleOverlayController
import com.charles.livecaptionn.overlay.OverlayCaptionMessage
import com.charles.livecaptionn.overlay.OverlayUiState
import com.charles.livecaptionn.settings.BubbleSide
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.service.CaptionPhase
import com.charles.livecaptionn.speech.RecognitionStatus
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** WindowManager synthetic UI captures only; no real audio or on-device model inference. */
@RunWith(AndroidJUnit4::class)
class BubbleOverlayUiTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun actualAndroidOverlayShowsAndHidesOneTranslatedBubble() {
        val context = instrumentation.targetContext
        assertEquals("com.hebi.livetranslate.debug", context.packageName)
        val permission = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(
                "appops set " + context.packageName + " SYSTEM_ALERT_WINDOW allow"
            )
        ).bufferedReader().use { it.readText() }
        assertTrue("Overlay permission required: " + permission, Settings.canDrawOverlays(context))
        val initial = CaptionSettings(captionPlacement = CaptionPlacement.BUBBLE, bubbleY = 360,
            bubbleSide = BubbleSide.RIGHT)
        val current = MutableStateFlow(initial)
        val preferences = object : SettingsRepository {
            override val settingsFlow: Flow<CaptionSettings> = current
            override suspend fun update(transform: (CaptionSettings) -> CaptionSettings) {
                current.value = transform(current.value)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var controller: BubbleOverlayController? = null
        var stopCount = 0
        val idle = OverlayUiState(status = RecognitionStatus.LISTENING, phase = CaptionPhase.WAITING)
        val active = idle.copy(phase = CaptionPhase.PROCESSING, translating = true, messages = listOf(OverlayCaptionMessage(
            100L, "We're crossing the mountains.", "이제 산을 넘어갑니다.", true
        )))
        val output = File(context.getExternalFilesDir(null), "bubble-captures")
        assertTrue(output.isDirectory || output.mkdirs())
        try {
            activity.scenario.onActivity { screen ->
                screen.showSampleFrame()
                controller = BubbleOverlayController(
                    screen.applicationContext, scope, preferences, {}, { stopCount++ }
                )
                controller!!.show(initial)
                controller!!.update(idle, initial)
            }
            val before = capture(output, "bubble-01-idle.png")
            activity.scenario.onActivity { controller!!.update(active, initial) }
            val during = capture(output, "bubble-02-translation.png")
            assertFalse("Translated synthetic text must change visible pixels", before.sameAs(during))
            before.recycle()
            during.recycle()
            activity.scenario.onActivity {
                val close = "이 자막 숨기기"
                val action = requireNotNull(visibleOverlayAction(close))
                val minTarget = 48 * action.resources.displayMetrics.density
                assertTrue(action.width >= minTarget && action.height >= minTarget)
                assertTrue(action.performClick())
                assertEquals(null, visibleOverlayAction(close))
                val corrected = active.messages.single().copy(translatedText = "같은 구간의 교정 자막")
                controller!!.update(active.copy(messages = listOf(corrected)), initial)
                assertEquals(null, visibleOverlayAction(close))
                requireNotNull(visibleOverlayAction("번역 버블 설정 열기"))
                controller!!.update(active.copy(messages = listOf(corrected.copy(id = 101L))), initial)
                requireNotNull(visibleOverlayAction(close))
                assertEquals(0, stopCount)
                controller!!.update(active.copy(statusDetail = "연결 복구 중"), initial)
            }
            capture(output, "bubble-03-recovery.png").recycle()
            activity.scenario.onActivity {
                val notice = requireNotNull(visibleOverlayAction("다시 연결 중"))
                assertTrue(notice.visibleOverlayChildren().any { it is ProgressBar && it.isIndeterminate })
                controller!!.update(idle.copy(statusDetail = "재생 소리 대기 중"), initial)
                requireNotNull(visibleOverlayAction("재생 소리 대기 중"))
                assertEquals(null, visibleOverlayAction("다시 연결 중"))
                controller!!.update(active, initial)
                assertEquals(null, visibleOverlayAction("재생 소리 대기 중"))
                assertEquals(0, stopCount)
            }
            lateinit var button: View
            lateinit var position: List<Int>
            activity.scenario.onActivity {
                controller!!.update(idle, initial)
                button = requireNotNull(visibleOverlayAction("번역 버블 설정 열기"))
            }
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity {
                position = button.screenPosition()
                val actions = button.createAccessibilityNodeInfo().actionList
                assertTrue("No accessible move actions on the caption bubble",
                    actions.any { it.label == "버블 왼쪽으로 이동" })
                assertTrue(button.performAccessibilityAction(R.id.overlay_move_left, null))
            }
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity {
                assertTrue(button.screenPosition()[0] < position[0])
                requireNotNull(visibleOverlayAction("번역 버블 설정 열기"))
                assertTrue(button.performAccessibilityAction(R.id.overlay_move_right, null))
            }
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity { assertEquals(position, button.screenPosition()) }
            val delta = context.resources.displayMetrics.widthPixels * 2 / 3
            dragBubble(button, -delta, 80, cancel = true)
            activity.scenario.onActivity {
                assertEquals(position, button.screenPosition())
                assertEquals(initial, current.value)
            }
            dragBubble(button, -delta, 80)
            activity.scenario.onActivity {
                assertEquals(BubbleSide.LEFT, current.value.bubbleSide)
                assertEquals(initial.bubbleY + 80, current.value.bubbleY)
                assertTrue(button.screenPosition()[0] < button.width)
                requireNotNull(visibleOverlayAction("번역 버블 설정 열기"))
                controller!!.update(active.copy(messages = listOf(active.messages.single().copy(id = 102L))), current.value)
            }
            capture(output, "bubble-04-left.png").recycle()
            activity.scenario.onActivity {
                requireNotNull(visibleOverlayAction("이 자막 숨기기"))
                assertTrue(button.performClick())
                requireNotNull(visibleOverlayAction("번역 버블 설정 닫기"))
                assertTrue(button.performClick())
                controller!!.update(OverlayUiState(), current.value)
            }
            instrumentation.waitForIdleSync()
            dragBubble(button, delta, -80)
            activity.scenario.onActivity {
                assertEquals(BubbleSide.RIGHT, current.value.bubbleSide)
                assertEquals(position, button.screenPosition())
                assertEquals(0, stopCount)
            }
            assertTrue(File(output, "bubble-01-idle.png").length() > 0)
            assertTrue(File(output, "bubble-02-translation.png").length() > 0)
            val target = "/sdcard/Download/hebi-bubble-qa-captures"
            readShell("mkdir -p " + target)
            readShell("cp -R /sdcard/Android/data/" + context.packageName +
                "/files/bubble-captures/. " + target + "/")
            val exported = readShell("ls -1 " + target)
            assertTrue(exported.contains("bubble-01-idle.png"))
            assertTrue(exported.contains("bubble-02-translation.png"))
        } finally {
            activity.scenario.onActivity { controller?.hide() }
            scope.cancel()
        }
    }

    private fun readShell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)
        ).bufferedReader().use { it.readText() }

    private fun capture(directory: File, name: String): Bitmap {
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(1000, 10000)
        SystemClock.sleep(300)
        val shot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(directory, name).outputStream().use { stream ->
            assertTrue(shot.compress(Bitmap.CompressFormat.PNG, 100, stream))
        }
        return shot
    }
}
