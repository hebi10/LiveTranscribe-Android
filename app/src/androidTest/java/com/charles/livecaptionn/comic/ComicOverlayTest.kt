package com.charles.livecaptionn.comic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.input.InputManager
import android.media.ImageReader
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
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.MainActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The touch receiver belongs to this test. No projection, third-party app or real comic is used. */
@RunWith(AndroidJUnit4::class)
class ComicOverlayTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun aClosedBalloonHidesClippedPunctuationWithoutCoveringTheArtwork() {
        val original = Bitmap.createBitmap(300, 240, Bitmap.Config.ARGB_8888)
        val corrected = Bitmap.createBitmap(300, 240, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(original)
            val brush = Paint()
            canvas.drawColor(Color.BLACK)
            brush.color = Color.WHITE
            canvas.drawOval(70f, 40f, 230f, 200f, brush)
            brush.color = Color.BLACK
            canvas.drawRect(120f, 80f, 141f, 158f, brush)
            canvas.drawRect(178f, 88f, 189f, 144f, brush)
            // Concave tail. It has paper on both sides but is outside the balloon.
            canvas.drawRect(108f, 169f, 116f, 206f, brush)
            val block = ComicBlock("기차가 왔어!", 117, 82, 180, 158, background = Color.WHITE)
            val mask = original.comicPaper(listOf(block), Point(300, 240), .784f, 6).getValue(block.bounds)
            brush.shader = mask.shader
            Canvas(corrected).drawRect(0f, 0f, 300f, 240f, brush)
            assertEquals(0, Color.alpha(corrected.getPixel(69, 120)))
            assertEquals(255, Color.alpha(corrected.getPixel(188, 120)))
            assertEquals(255, Color.alpha(corrected.getPixel(98, 120)))
            assertEquals(0, Color.alpha(corrected.getPixel(110, 179)))
        } finally {
            corrected.recycle()
            original.recycle()
        }
    }


    private fun ensureOverlayPermission(context: Context) {
        assertEquals("com.hebi.livetranslate.debug", context.packageName)
        if (!Settings.canDrawOverlays(context)) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                "appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow"
            )).bufferedReader().use { it.readText() }
        }
        assertTrue(Settings.canDrawOverlays(context))
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun koreanInkKeepsStrongContrastInsideLightDarkAndSmallBalloons() {
        val context = instrumentation.targetContext
        ensureOverlayPermission(context)
        val display = Point()
        var overlay: ComicOverlay? = null
        lateinit var sources: List<ComicBlock>
        try {
            activity.scenario.onActivity { screen ->
                @Suppress("DEPRECATION")
                screen.windowManager.defaultDisplay.getRealSize(display)
                val x = display.x / 2
                val unit = minOf(display.x, display.y) / 100
                val top = display.y / 5
                val middle = display.y / 2
                val bottom = display.y * 4 / 5
                sources = listOf(
                    ComicBlock("내일은 비가 와요.", x - 22 * unit, top - 2 * unit,
                        x + 22 * unit, top + 2 * unit, background = Color.rgb(188, 188, 188)),
                    ComicBlock("어디야?", x - unit, middle - 8 * unit,
                        x + unit, middle + 8 * unit, dark = true, background = Color.rgb(85, 85, 85)),
                    ComicBlock("또 봐", x - 5 * unit, bottom - unit, x + 5 * unit, bottom + unit),
                )
                overlay = ComicOverlay(context).apply { show(sources, display.x, display.y) }
            }
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity {
                val layer = windows().single()
                val offset = IntArray(2)
                layer.getLocationOnScreen(offset)
                val drawing = Bitmap.createBitmap(layer.width, layer.height, Bitmap.Config.ARGB_8888)
                try {
                    layer.draw(Canvas(drawing))
                    assertEquals(ComicLayoutCounts(3, 3, 0), overlay!!.lastLayout)
                    val edgeDistance = (minOf(display.x, display.y) / 200).coerceAtLeast(1)
                    for ((index, source) in sources.withIndex()) {
                        var ink = 0
                        var contrastEdge = 0
                        for (y in source.top until source.bottom) for (x in source.left until source.right) {
                            val px = x - offset[0]
                            val py = y - offset[1]
                            val pixel = drawing.getPixel(px, py)
                            assertEquals("Missing backdrop $index", 255, Color.alpha(pixel))
                            val stroke = if (source.dark) Color.red(pixel) > 220 else Color.red(pixel) < 35
                            if (stroke) {
                                ink++
                                val edge = drawing.getPixel(px + edgeDistance, py)
                                if (if (source.dark) Color.red(edge) < 20 else Color.red(edge) > 235) {
                                    contrastEdge++
                                }
                            }
                        }
                        assertTrue("Lettering moved outside its source $index", ink > 25)
                        assertTrue("Weak contrast around Korean strokes $index", contrastEdge > 5)
                    }
                } finally {
                    drawing.recycle()
                }
            }
        } finally {
            activity.scenario.onActivity { overlay?.close() }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun sourceInkFadesIntoLightAndDarkPaperAfterWindowComposition() {
        val context = instrumentation.targetContext
        ensureOverlayPermission(context)
        val input = ImageReader.newInstance(400, 800, PixelFormat.RGBA_8888, 4)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val ready = CountDownLatch(1)
        val display = Point()
        lateinit var overlay: ComicOverlay
        lateinit var frames: ComicFrames
        activity.scenario.onActivity { screen ->
            @Suppress("DEPRECATION")
            screen.windowManager.defaultDisplay.getRealSize(display)
            overlay = ComicOverlay(context)
            val blocks = listOf(
                ComicBlock("First", 100, 160, 300, 260),
                ComicBlock("Second", 100, 540, 300, 640, dark = true)
            )
            frames = ComicFrames(scope, input, { blocks },
                ComicTranslation("en") { _, words -> words.map { "번역\n번역\n번역" } }, overlay, {}, {},
                onDialogue = { if (it.size == 2) ready.countDown() })
            frames.setVisible(true)
        }
        try {
            val page = input.surface.lockCanvas(null)
            try {
                page.drawColor(Color.WHITE)
                val paint = Paint().apply { color = Color.BLACK }
                page.drawRect(0f, 400f, 400f, 800f, paint)
                // The reader may mistake a balloon border crossing the crop for a bracket.
                page.drawRect(101f, 137f, 105f, 277f, paint)
                page.drawRect(136f, 168f, 156f, 251f, paint)
                page.drawRect(190f, 168f, 210f, 251f, paint)
                paint.color = Color.WHITE
                page.drawRect(136f, 548f, 156f, 631f, paint)
                page.drawRect(190f, 548f, 210f, 631f, paint)
            } finally { input.surface.unlockCanvasAndPost(page) }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            activity.scenario.onActivity {
                val layer = windows().single()
                val alpha = (layer.layoutParams as WindowManager.LayoutParams).alpha
                val offset = IntArray(2)
                layer.getLocationOnScreen(offset)
                val image = Bitmap.createBitmap(layer.width, layer.height, Bitmap.Config.ARGB_8888)
                try {
                    layer.draw(Canvas(image))
                    fun shade(x: Int, y: Int, below: Int): Float {
                        val px = image.getPixel(x * display.x / 400 - offset[0], y * display.y / 800 - offset[1])
                        val opacity = alpha * Color.alpha(px) / 255f
                        return Color.red(px) * opacity + below * (1 - opacity)
                    }
                    assertTrue("Balloon contour covered", shade(103, 180, 0) < 12f)
                    for ((y, paper) in listOf(180 to 255, 560 to 0)) {
                        val difference = kotlin.math.abs(shade(146, y, 255 - paper) - shade(170, y, paper))
                        assertTrue("Residual ink at y=$y: $difference", difference <= 4f)
                        assertEquals(paper.toFloat(), shade(70, y, paper), 0f)
                        // Each of the three lines must be visible across the original ink.
                        var lines = 0
                        var quiet = 4
                        for (yy in y - 8..y + 68) {
                            val ink = (192..208).any { xx ->
                                val value = shade(xx, yy, 255 - paper)
                                if (paper == 255) value < 115 else value > 140
                            }
                            if (ink && quiet >= 4) lines++
                            quiet = if (ink) 0 else quiet + 1
                        }
                        assertEquals("Visible Korean lines", 3, lines)
                        // The original must also disappear inside the translated glyphs.
                        for (yy in y + 8..y + 48) for (xx in 192..208) {
                            val underInk = shade(xx, yy, 255 - paper)
                            assertTrue("Uneven translated stroke $underInk", underInk in 50f..205f)
                        }
                    }
                } finally { image.recycle() }
            }
        } finally {
            activity.scenario.onActivity { frames.close(); overlay.close() }
            scope.cancel()
            input.close()
        }
    }

    @Test fun tapAndDragReachTheReaderThroughOneTranslatedWindow() {
        val context = instrumentation.targetContext
        ensureOverlayPermission(context)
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
                assertEquals(ComicLayoutCounts(1, 1, 0), overlay!!.lastLayout)
                val longLine = column.copy(text = "이 대사의 끝도 전체 번역에서 확인합니다. ".repeat(400))
                overlay!!.show(listOf(longLine, column.copy(text = " ")), display.x / 2, display.y / 2)
                assertEquals(ComicLayoutCounts(2, 1, 1), overlay!!.lastLayout)
                overlay!!.showHint("준비 중", display.x, display.y)
                assertEquals(ComicLayoutCounts(), overlay!!.lastLayout)
                overlay!!.show(listOf(column), display.x / 2, display.y / 2)
                overlay!!.hide()
                assertEquals(ComicLayoutCounts(), overlay!!.lastLayout)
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
