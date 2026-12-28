package com.charles.livecaptionn.comic

import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.ImageReader
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.MainActivity
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real RGBA reader and Android window. Fault injection uses a fixed OCR result and no network. */
@RunWith(AndroidJUnit4::class)
class ComicFramesTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    @Test fun pausingIgnoresAnInFlightReplyAndResumesFromAFreshFrame() {
        val input = ImageReader.newInstance(640, 960, PixelFormat.RGBA_8888, 4)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val calls = LinkedBlockingQueue<String>()
        val late = CompletableDeferred<Unit>()
        val denied = CountDownLatch(1)
        val failures = LinkedBlockingQueue<String>()
        lateinit var overlay: ComicOverlay
        lateinit var frames: ComicFrames
        fun page(color: Int) {
            val canvas = input.surface.lockCanvas(null)
            try { canvas.drawColor(color) } finally { input.surface.unlockCanvasAndPost(canvas) }
        }
        try {
            activity.scenario.onActivity { screen ->
                overlay = ComicOverlay(screen)
                val translator = ComicTranslation(true, "auto") { _, texts ->
                    calls.offer(texts.single())
                    if (texts.single() != "First") throw ComicAuthBlocked()
                    withContext(NonCancellable) { late.await() }
                    listOf("이전 장")
                }
                frames = ComicFrames(scope, input, { bitmap ->
                    val text = when (bitmap.getPixel(300, 400)) {
                        Color.WHITE -> "First"
                        Color.BLACK -> "Hidden"
                        else -> "New"
                    }
                    listOf(ComicBlock(text, 100, 100, 200, 160))
                }, translator, overlay, {}, { failures.offer(it) }, onAuthBlocked = { denied.countDown() })
                frames.setVisible(true)
            }
            page(Color.WHITE)
            assertEquals("First", calls.poll(4, TimeUnit.SECONDS))
            activity.scenario.onActivity {
                frames.setVisible(false)
                assertFalse(frames.retryCurrentPage())
                late.complete(Unit)
            }
            page(Color.BLACK)
            assertNull(calls.poll(600, TimeUnit.MILLISECONDS))
            activity.scenario.onActivity {
                assertTrue(overlay.covered.isEmpty())
                frames.setVisible(true)
            }
            page(Color.GRAY)
            assertEquals("New", calls.poll(4, TimeUnit.SECONDS))
            assertTrue(denied.await(3, TimeUnit.SECONDS))
            assertTrue(failures.isEmpty())
        } finally {
            late.complete(Unit)
            activity.scenario.onActivity {
                scope.cancel()
                frames.close()
                overlay.close()
                input.close()
            }
        }
    }

    @Test fun selectionReadsOnlyItsCropAndReturnsFullPageCoordinates() = kotlinx.coroutines.runBlocking {
        val page = android.graphics.Bitmap.createBitmap(800, 1200, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            page.eraseColor(Color.WHITE)
            val result = page.readComicRegion(ComicBox(200, 100, 550, 300)) { crop ->
                assertEquals(350, crop.width)
                assertEquals(200, crop.height)
                listOf(ComicBlock("手紙", 12, 10, 60, 40, hasFurigana = true))
            }.single()
            assertTrue(result.hasFurigana)
            assertEquals(listOf(212, 110, 260, 140), listOf(result.left, result.top, result.right, result.bottom))
            assertFalse(page.isRecycled)
        } finally { page.recycle() }
    }

    @Test fun recoverablePageErrorsAllowATapToRereadTheOriginalWithoutEndingSharing() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals("com.hebi.livetranslate.debug", context.packageName)
        if (!Settings.canDrawOverlays(context)) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                "appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow"
            )).bufferedReader().use { it.readText() }
        }
        val input = ImageReader.newInstance(640, 960, PixelFormat.RGBA_8888, 4)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val failures = LinkedBlockingQueue<String>()
        val idle = LinkedBlockingQueue<Boolean>()
        val limits = LinkedBlockingQueue<Boolean>()
        val attempts = AtomicInteger()
        val detailed = AtomicInteger()
        val interrupted = AtomicInteger()
        val sample = ComicBlock("Go!", 225, 310, 305, 355)
        val control = Rect(10, 730, 350, 850)
        lateinit var overlay: ComicOverlay
        lateinit var pipeline: ComicFrames
        fun draw(background: Int = Color.WHITE) {
            val canvas = input.surface.lockCanvas(null)
            try {
                canvas.drawColor(background)
                canvas.drawRect(control, Paint().apply { color = Color.BLACK })
            } finally {
                input.surface.unlockCanvasAndPost(canvas)
            }
        }
        try {
            activity.scenario.onActivity {
                overlay = ComicOverlay(context)
                val translator = ComicTranslation(true, "en") { _, _ ->
                    when (attempts.incrementAndGet()) {
                        1 -> throw IOException("server")
                        2 -> listOf("가!")
                        3 -> throw IOException("invalid")
                        4 -> throw ComicRateLimited(retryAllowed = false, retryAfterMs = 3_000)
                        else -> throw ComicAuthBlocked()
                    }
                }
                pipeline = ComicFrames(scope, input, { image ->
                    assertEquals(Color.WHITE, image.getPixel(25, 780))
                    listOf(sample)
                }, translator, overlay, {}, { failures.offer(it) },
                    controlBounds = { _, _ -> listOf(control) },
                    onAuthBlocked = { failures.offer("auth") },
                    onBusyChanged = { if (!it) idle.offer(true) },
                    onRetryBlocked = { limits.offer(it) },
                    readDetailed = {
                        detailed.incrementAndGet()
                        listOf(sample)
                    },
                    onPageFailed = { interrupted.incrementAndGet() })
                pipeline.setVisible(true)
            }
            draw()
            assertEquals(true, idle.poll(5, TimeUnit.SECONDS))
            repeat(3) {
                activity.scenario.onActivity {
                    assertTrue(failures.isEmpty())
                    assertTrue(pipeline.retryCurrentPage(waitForSurface = true))
                    assertFalse(pipeline.retryCurrentPage())
                    assertTrue(overlay.covered.isEmpty())
                    assertTrue(pipeline.resumeRetryCapture())
                    assertFalse(pipeline.resumeRetryCapture())
                }
                draw()
                assertEquals(true, idle.poll(5, TimeUnit.SECONDS))
                activity.scenario.onActivity {
                    assertTrue(overlay.covered.any { it.contains(255, 320) })
                }
            }
            assertEquals(true, limits.poll(2, TimeUnit.SECONDS))
            activity.scenario.onActivity { assertFalse(pipeline.retryCurrentPage()) }
            draw(Color.DKGRAY)
            assertEquals(true, idle.poll(5, TimeUnit.SECONDS))
            assertEquals(4, attempts.get())
            assertEquals(false, limits.poll(5, TimeUnit.SECONDS))
            activity.scenario.onActivity { assertTrue(pipeline.retryCurrentPage()) }
            draw(Color.DKGRAY)
            assertEquals(true, idle.poll(5, TimeUnit.SECONDS))
            assertEquals("auth", failures.poll(2, TimeUnit.SECONDS))
            assertEquals(5, attempts.get())
            assertEquals(4, detailed.get())
            assertEquals(4, interrupted.get())
            activity.scenario.onActivity {
                assertFalse(pipeline.retryCurrentPage())
                assertTrue(overlay.covered.isEmpty())
            }
        } finally {
            instrumentation.runOnMainSync {
                scope.cancel()
                pipeline.close()
                overlay.close()
                input.close()
            }
        }
    }

    @Test fun stillJapanesePageRecoversAfterBusyResponseAndBlankPageShowsHelp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals("com.hebi.livetranslate.debug", context.packageName)
        if (!Settings.canDrawOverlays(context)) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                "appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow"
            )).bufferedReader().use { it.readText() }
        }
        val frames = ImageReader.newInstance(640, 960, PixelFormat.RGBA_8888, 4)
        val visible = LinkedBlockingQueue<String>()
        val attempts = AtomicInteger()
        val retry = CountDownLatch(1)
        val complete = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val ocr = ComicOcr("ja")
        lateinit var overlay: ComicOverlay
        lateinit var pipeline: ComicFrames
        fun draw(dialogue: Boolean, blink: Boolean = false, lateText: Boolean = false) {
            val canvas = frames.surface.lockCanvas(null)
            try {
                canvas.drawColor(Color.WHITE)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.BLACK
                    textLocale = Locale.JAPAN
                    textSize = 66f
                }
                if (dialogue) {
                    "もう着くよ".forEachIndexed { i, ch ->
                        canvas.drawText(ch.toString(), 350f, 230f + 74f * i, paint)
                    }
                }
                if (!dialogue) canvas.drawRect(10f, 0f, 30f, 960f, paint)
                if (lateText) {
                    paint.textSize = 24f
                    canvas.drawText("またね", 295f, 520f, paint)
                }
                if (blink) {
                    // Simulate both a blinking badge and the status strip above the reading area.
                    canvas.drawRect(580f, 30f, 610f, 80f, paint)
                    canvas.drawRect(50f, 20f, 200f, 30f, paint)
                }
            } finally {
                frames.surface.unlockCanvasAndPost(canvas)
            }
        }
        try {
            activity.scenario.onActivity {
                overlay = ComicOverlay(context)
                val translator = ComicTranslation(online = true, source = "ja") { _, text ->
                    if (attempts.incrementAndGet() == 1) throw ComicRateLimited()
                    retry.countDown()
                    complete.await()
                    text.map { "곧 도착해." }
                }
                pipeline = ComicFrames(scope, frames, ocr::read, translator, overlay, { visible.offer(it) },
                    { visible.offer("실패 " + it) })
                pipeline.setVisible(true)
            }
            draw(dialogue = true)
            assertEquals("말풍선을 번역하고 있습니다.", visible.poll(15, TimeUnit.SECONDS))
            draw(dialogue = true, blink = true)
            assertTrue(retry.await(6, TimeUnit.SECONDS))
            activity.scenario.onActivity {
                assertTrue("Show progress while a slow reply is pending", overlay.covered.isNotEmpty())
            }
            complete.complete(Unit)
            assertEquals("스크롤을 멈추면 다음 대사를 번역합니다.", visible.poll(6, TimeUnit.SECONDS))
            assertEquals(2, attempts.get())
            activity.scenario.onActivity {
                assertTrue("Replace the hint with the lettering", overlay.covered.any { it.contains(370, 320) })
            }
            draw(dialogue = false)
            assertTrue(visible.poll(6, TimeUnit.SECONDS).orEmpty().contains("확대"))
            activity.scenario.onActivity {
                assertTrue("No dialogue must show a touch-through hint", overlay.covered.isNotEmpty())
            }
            // A reader can finish loading a short line after the initial, blank page.
            draw(dialogue = false, lateText = true)
            assertEquals("말풍선을 번역하고 있습니다.", visible.poll(6, TimeUnit.SECONDS))
            assertEquals("스크롤을 멈추면 다음 대사를 번역합니다.", visible.poll(6, TimeUnit.SECONDS))
            activity.scenario.onActivity {
                assertTrue(overlay.covered.any { it.contains(320, 510) })
                pipeline.setVisible(false)
                assertTrue(overlay.covered.isEmpty())
            }
            assertEquals(3, attempts.get())
        } finally {
            instrumentation.runOnMainSync {
                scope.cancel()
                pipeline.close()
                overlay.close()
                frames.close()
                ocr.close()
            }
        }
    }
    @Test fun aSingleFrameWithSmallTextIsRecoveredWhileBlankRecognitionIsStillRunning() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals("com.hebi.livetranslate.debug", context.packageName)
        if (!Settings.canDrawOverlays(context)) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                "appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow"
            )).bufferedReader().use { it.readText() }
        }
        val frames = ImageReader.newInstance(640, 960, PixelFormat.RGBA_8888, 4)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val reading = CountDownLatch(1)
        val resumeBlankRead = CompletableDeferred<Unit>()
        val statuses = LinkedBlockingQueue<String>()
        val painter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textLocale = Locale.JAPAN
            textSize = 24f
        }
        val ocr = ComicOcr("ja")
        lateinit var overlay: ComicOverlay
        lateinit var pipeline: ComicFrames
        fun draw(hasDialogue: Boolean) {
            val canvas = frames.surface.lockCanvas(null)
            try {
                canvas.drawColor(Color.WHITE)
                if (hasDialogue) canvas.drawText("またね", 295f, 520f, painter)
            } finally {
                frames.surface.unlockCanvasAndPost(canvas)
            }
        }
        try {
            activity.scenario.onActivity {
                overlay = ComicOverlay(context)
                val translator = ComicTranslation(online = true, source = "ja") { _, texts -> texts.map { "또 보자." } }
                pipeline = ComicFrames(scope, frames, { bitmap ->
                    reading.countDown()
                    resumeBlankRead.await()
                    ocr.read(bitmap)
                }, translator, overlay, { statuses.offer(it) }, { statuses.offer("실패 " + it) })
                pipeline.setVisible(true)
            }
            draw(hasDialogue = false)
            assertTrue(reading.await(6, TimeUnit.SECONDS))
            // Let the initial frame reach the quiet boundary while OCR is deliberately held.
            SystemClock.sleep(ComicMotion.QUIET_MS)
            draw(hasDialogue = true)
            SystemClock.sleep(3 * ComicMotion.SAMPLE_MS)
            resumeBlankRead.complete(Unit)
            assertEquals("말풍선을 번역하고 있습니다.", statuses.poll(8, TimeUnit.SECONDS))
            assertEquals("스크롤을 멈추면 다음 대사를 번역합니다.", statuses.poll(8, TimeUnit.SECONDS))
            activity.scenario.onActivity {
                assertTrue(overlay.covered.any { it.contains(320, 510) })
            }
        } finally {
            instrumentation.runOnMainSync {
                scope.cancel()
                pipeline.close()
                overlay.close()
                frames.close()
                ocr.close()
            }
        }
    }
}
