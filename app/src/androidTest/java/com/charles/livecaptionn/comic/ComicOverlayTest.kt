package com.charles.livecaptionn.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Point
import android.hardware.input.InputManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The touch receiver belongs to this test. No projection, third-party app or real comic is used. */
@RunWith(AndroidJUnit4::class)
class ComicOverlayTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before fun allowDebugOverlay() {
        val context = instrumentation.targetContext
        assertEquals("com.hebi.livetranslate.debug", context.packageName)
        if (!Settings.canDrawOverlays(context)) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                "appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow"
            )).bufferedReader().use { it.readText() }
        }
        assertTrue(Settings.canDrawOverlays(context))
    }

    @Test fun overlappingSourcesKeepTheInkOfBothTranslations() {
        val first = ComicBlock("이리 와!", 150, 280, 210, 360)
        val second = first.copy(text = "잠깐만!")
        lateinit var overlay: ComicOverlay
        activity.scenario.onActivity {
            overlay = ComicOverlay(instrumentation.targetContext)
            overlay.show(listOf(first), 360, 640)
        }
        try {
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity {
                val view = windows().single()
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val row = IntArray(view.width)
                fun ink(blocks: List<ComicBlock>): Int {
                    overlay.show(blocks, 360, 640)
                    bitmap.eraseColor(Color.TRANSPARENT)
                    view.draw(canvas)
                    var total = 0
                    for (y in 0 until bitmap.height) {
                        bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
                        total += row.count { Color.alpha(it) > 128 && Color.red(it) < 128 }
                    }
                    return total
                }
                try {
                    val firstInk = ink(listOf(first))
                    val secondInk = ink(listOf(second))
                    assertTrue(firstInk > 0 && secondInk > 0)
                    // Allow for rounding differences in glyph rasterization after moving a label.
                    val combined = ink(listOf(first, second))
                    assertTrue("Lost ink: $combined of ${firstInk + secondInk}",
                        combined >= (firstInk + secondInk) * 0.95)
                } finally {
                    bitmap.recycle()
                }
            }
        } finally {
            activity.scenario.onActivity { overlay.close() }
        }
    }

    @Test fun tapAndDragReachTheReaderThroughOneTranslatedWindow() {
        val context = instrumentation.targetContext
        val display = Point()
        val received = mutableListOf<Int>()
        var overlay: ComicOverlay? = null
        try {
            activity.scenario.onActivity { screen ->
                @Suppress("DEPRECATION")
                screen.windowManager.defaultDisplay.getRealSize(display)
                val reader = View(screen).apply {
                    setOnTouchListener { _, event -> received.add(event.actionMasked) }
                }
                screen.addContentView(reader, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                overlay = ComicOverlay(context)
            }
            val x = display.x / 4
            val y = display.y / 4
            val column = ComicBlock("어디로 가는 거야?", x - 8, y - 50, x + 8, y + 50)
            activity.scenario.onActivity {
                overlay!!.show(listOf(column), display.x / 2, display.y / 2)
                overlay!!.show(listOf(column.copy(dark = true)), display.x / 2, display.y / 2)
            }
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity {
                val view = windows().single()
                val params = view.layoutParams as WindowManager.LayoutParams
                assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
                assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
                assertEquals(0, params.flags and WindowManager.LayoutParams.FLAG_SECURE)
                if (Build.VERSION.SDK_INT >= 31) {
                    val limit = context.getSystemService(InputManager::class.java)!!.maximumObscuringOpacityForTouch
                    assertTrue(params.alpha > 0f && params.alpha < limit)
                }
                val mask = overlay!!.covered.single()
                assertTrue(mask.contains(column.left, column.top, column.right, column.bottom))
                assertTrue(mask.width() > column.right - column.left)
                assertFalse(mask.contains(0, 0))
                val drawing = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(drawing))
                val offset = IntArray(2)
                view.getLocationOnScreen(offset)
                assertTrue(Color.alpha(drawing.getPixel(2 * x - offset[0], 2 * y - offset[1])) > 0)
                assertEquals(Color.TRANSPARENT, drawing.getPixel(0, 0))
                drawing.recycle()
            }
            gesture(display.x / 2f, display.y / 2f, drag = false)
            gesture(display.x / 2f, display.y / 2f, drag = true)
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity {
                assertEquals(2, received.count { it == MotionEvent.ACTION_DOWN })
                assertTrue(MotionEvent.ACTION_MOVE in received)
                assertEquals(2, received.count { it == MotionEvent.ACTION_UP })
                overlay!!.hide()
                assertTrue(overlay!!.covered.isEmpty())
                assertTrue(windows().none { it.isShown })
                overlay!!.show(listOf(column), display.x / 2, display.y / 2)
                overlay!!.close()
                assertTrue(overlay!!.covered.isEmpty())
                assertTrue(windows().isEmpty())
            }
        } finally {
            activity.scenario.onActivity { overlay?.close() }
        }
    }

    private fun windows() = WindowInspector.getGlobalWindowViews().filter {
        (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    }

    private fun gesture(x: Float, y: Float, drag: Boolean) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, toY: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, toY, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.sendPointerSync(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, y)
        if (drag) send(MotionEvent.ACTION_MOVE, y / 2)
        send(MotionEvent.ACTION_UP, if (drag) y / 2 else y)
    }
}
