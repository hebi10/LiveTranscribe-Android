package com.charles.livecaptionn.comic

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.MainActivity
import com.charles.livecaptionn.captureTranslationUi
import com.charles.livecaptionn.dragBubble
import com.charles.livecaptionn.screenPosition
import com.charles.livecaptionn.showSampleFrame
import com.charles.livecaptionn.visibleOverlayAction
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComicControlsTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val test = InstrumentationRegistry.getInstrumentation()

    private fun root() = WindowInspector.getGlobalWindowViews().single {
        (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } as ViewGroup

    private fun label(text: String) = root().descendants.filterIsInstance<TextView>().single { it.text.toString() == text }

    @Test fun onlyTheSmallToolbarAcceptsTouchesAndRetryRequiresAnActivePage() {
        val context = test.targetContext
        assertEquals("com.hebi.livetranslate.debug", context.packageName)
        if (!Settings.canDrawOverlays(context)) {
            ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(
                "appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow"
            )).bufferedReader().use { it.readText() }
        }
        assertTrue(Settings.canDrawOverlays(context))
        var toggles = 0
        var retries = 0
        var regions = 0
        var original = false
        lateinit var anchor: List<Int>
        lateinit var button: View
        var stops = 0
        lateinit var controls: ComicControls
        val running = ComicControlState(240_000, 5_160_000)
        test.runOnMainSync {
            controls = ComicControls(context, { toggles++ }, { retries++ }, { stops++ },
                { regions++ }, { original = it })
        }
        try {
            activity.scenario.onActivity {
                it.showSampleFrame()
                controls.render(running)
            }
            test.waitForIdleSync()
            test.runOnMainSync {
                val view = root()
                val flags = (view.layoutParams as WindowManager.LayoutParams).flags
                assertTrue(flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL != 0)
                assertFalse(flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
                assertTrue(controls.bounds(540, 960).single().width() < 540)
                val size = (48 * view.resources.displayMetrics.density).roundToInt()
                button = requireNotNull(visibleOverlayAction("만화 번역 메뉴 열기"))
                assertEquals(size, view.width)
                assertEquals(size, view.height)
                assertFalse(label("일시정지").isShown)
                assertFalse(label("다시 번역").isShown)
                anchor = button.screenPosition()
            }
            captureTranslationUi("comic-bubble", button)
            // Move across the midpoint but stop short of the left edge, near the bottom.
            val display = context.resources.displayMetrics
            dragBubble(button, -display.widthPixels * 2 / 3, display.heightPixels * 2 / 3)
            test.runOnMainSync {
                val position = button.screenPosition()
                assertTrue(position[0] < button.width)
                assertTrue(position[1] > anchor[1])
                assertFalse(label("다시 번역").isShown)
                anchor = position
                controls.setDialogue(listOf(ComicBlock("이미 번역한 말풍선", 80, 100, 180, 160)))
                assertTrue(button.performClick())
            }
            test.waitForIdleSync()
            captureTranslationUi("comic-menu", button)
            test.runOnMainSync {
                assertEquals(anchor, requireNotNull(visibleOverlayAction("만화 번역 메뉴 닫기")).screenPosition())
                assertTrue(label("사용 04:00").isShown)
                assertTrue(label("공유 종료까지 86:00").isShown)
                assertTrue(label("원문 보기").isShown)
                assertTrue(label("전체 번역 보기").isShown)
                assertTrue(label("일시정지").height >= button.height)
                assertTrue(label("일시정지").width >= button.width)
                assertTrue(label("일시정지").screenPosition()[1] < anchor[1])
                assertTrue(button.performClick())
            }
            test.waitForIdleSync()
            test.runOnMainSync {
                assertEquals(anchor, button.screenPosition())
                assertEquals(button.width, root().width)
                assertEquals(button.height, root().height)
                assertTrue(button.performClick())
            }
            test.waitForIdleSync()
            test.runOnMainSync {
                label("영역 다시 읽기").performClick()
                assertEquals(1, regions)
                controls.setDialogue(listOf(ComicBlock("긴 말풍선 끝까지", 80, 100, 180, 160)))
                label("원문 보기").performClick()
                assertTrue(original)
                label("번역 보기").performClick()
                assertFalse(original)
                label("전체 번역 보기").performClick()
                assertTrue(label("긴 말풍선 끝까지").isShown)
                controls.setDialogue(emptyList())
                assertFalse(label("전체 번역 보기").isShown)
                label("다시 번역").performClick()
                assertEquals(1, retries)
                controls.render(running.copy(busy = true))
                assertFalse(label("영역 다시 읽기").isEnabled)
                controls.setDialogue(listOf(ComicBlock("첫 답변", 80, 100, 180, 160)))
                assertFalse(label("원문 보기").isEnabled)
                controls.setDialogue(emptyList())
                assertFalse(label("다시 번역").isEnabled)
                controls.render(running.copy(limited = true))
                assertFalse(label("다시 번역").isEnabled)
                label("일시정지").performClick()
                controls.render(running.copy(paused = true))
                assertFalse(label("다시 번역").isEnabled)
                label("번역 시작").performClick()
                assertEquals(2, toggles)
                controls.render(running.copy(blocked = true, paused = true))
                assertFalse(label("번역 시작").isEnabled)
                label("공유 종료").performClick()
                assertEquals(1, stops)
                controls.hide()
                assertTrue(controls.bounds(540, 960).isEmpty())
                assertEquals(View.INVISIBLE, root().visibility)
            }
            val selected = mutableListOf<ComicBox?>()
            for (tap in listOf(true, false)) {
                test.runOnMainSync { controls.selectRegion { selected += it } }
                test.waitForIdleSync()
                test.runOnMainSync {
                    val picker = WindowInspector.getGlobalWindowViews().filterIsInstance<ComicRegionSelector>().single()
                    val start = SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val to = !tap && action == MotionEvent.ACTION_UP
                        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                            if (to) 40f else 240f, if (to) 60f else 320f, 0)
                        try { picker.dispatchTouchEvent(event) } finally { event.recycle() }
                    }
                }
                test.waitForIdleSync()
                test.runOnMainSync {
                    assertTrue(WindowInspector.getGlobalWindowViews().none { it is ComicRegionSelector })
                }
            }
            assertEquals(2, selected.size)
            assertEquals(null, selected.first())
            assertEquals(200, selected.last()?.width)
            assertEquals(260, selected.last()?.height)
        } finally {
            test.runOnMainSync { controls.close() }
        }
    }
}
