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
        var menuTop = 0
        var stops = 0
        var originalTop = 0
        lateinit var controls: ComicControls
        val running = ComicControlState(240_000, 5_160_000)
        test.runOnMainSync {
            controls = ComicControls(context, { toggles++ }, { retries++ }, { stops++ },
                { regions++ }, { original = it })
        }
        try {
            test.runOnMainSync { controls.render(running) }
            test.waitForIdleSync()
            test.runOnMainSync {
                val view = root()
                val flags = (view.layoutParams as WindowManager.LayoutParams).flags
                assertTrue(flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL != 0)
                assertFalse(flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
                assertTrue(controls.bounds(540, 960).single().width() < 540)
                val min = (48 * view.resources.displayMetrics.density).toInt()
                for (item in listOf(label("사용 04:00"), label("일시정지"))) {
                    assertTrue(item.width >= min && item.height >= min)
                }
                originalTop = controls.bounds(540, 960).single().top
                val handle = label("사용 04:00")
                val start = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
                    val y = if (action == MotionEvent.ACTION_DOWN) 4f else min.toFloat()
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 10f, y, 0)
                    try { handle.dispatchTouchEvent(event) } finally { event.recycle() }
                }
            }
            test.waitForIdleSync()
            test.runOnMainSync {
                assertTrue(controls.bounds(540, 960).single().top > originalTop)
                assertFalse(label("다시 번역").isShown)
                menuTop = IntArray(2).also { label("메뉴").getLocationOnScreen(it) }[1]
                label("메뉴").performClick()
            }
            test.waitForIdleSync()
            test.runOnMainSync {
                assertTrue(label("공유 종료까지 86:00").isShown)
                assertEquals(menuTop, IntArray(2).also { label("닫기").getLocationOnScreen(it) }[1])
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
