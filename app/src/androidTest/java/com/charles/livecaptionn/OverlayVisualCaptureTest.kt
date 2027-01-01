package com.charles.livecaptionn

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.comic.ComicBlock
import com.charles.livecaptionn.comic.ComicControlsTest
import com.charles.livecaptionn.comic.ComicFramesTest
import com.charles.livecaptionn.comic.ComicImageOutputTest
import com.charles.livecaptionn.comic.ComicMotion
import com.charles.livecaptionn.comic.ComicOcr
import com.charles.livecaptionn.comic.ComicOcrTest
import com.charles.livecaptionn.comic.ComicOverlay
import com.charles.livecaptionn.comic.ComicOverlayTest
import com.charles.livecaptionn.comic.ComicScreenTest
import com.charles.livecaptionn.data.SettingsRepository
import com.charles.livecaptionn.overlay.OverlayCaptionMessage
import com.charles.livecaptionn.overlay.OverlayColors
import com.charles.livecaptionn.overlay.OverlayController
import com.charles.livecaptionn.overlay.OverlayUiState
import com.charles.livecaptionn.service.CaptionPhase
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.speech.RecognitionStatus
import com.charles.livecaptionn.speech.CAPTION_RESPONSE_WAIT
import com.charles.livecaptionn.ui.l10n.KoreanUiStrings
import com.charles.livecaptionn.update.PlayUpdateDialogTest
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Suite

/** In-app still frame below the real WindowManager views. No capture permission or media playback. */
internal fun MainActivity.showSampleFrame(): ImageView = ImageView(this).apply {
    scaleType = ImageView.ScaleType.CENTER_CROP
    setImageResource(R.drawable.alpine_railway)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    addContentView(this, ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
}

/** Inspect only this test app's own overlay windows. No access to the underlying player. */
internal fun visibleOverlayAction(description: String): View? {
    fun find(view: View): View? {
        if (!view.isShown) return null
        if (view.contentDescription?.toString() == description) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
        }
        return null
    }
    return WindowInspector.getGlobalWindowViews()
        .filter { (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY }
        .firstNotNullOfOrNull(::find)
}

internal fun View.screenPosition() = IntArray(2).also { getLocationOnScreen(it) }.toList()

/** Drive the real overlay button and verify that it follows the finger before it docks. */
internal fun dragBubble(button: View, dx: Int, dy: Int, cancel: Boolean = false) {
    val test = InstrumentationRegistry.getInstrumentation()
    val down = SystemClock.uptimeMillis()
    fun send(action: Int, deltaX: Int, deltaY: Int) = test.runOnMainSync {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
            button.width / 2f + deltaX, button.height / 2f + deltaY, 0)
        try { assertTrue(button.dispatchTouchEvent(event)) } finally { event.recycle() }
    }
    lateinit var start: List<Int>
    test.runOnMainSync { start = button.screenPosition() }
    send(MotionEvent.ACTION_DOWN, 0, 0)
    send(MotionEvent.ACTION_MOVE, dx, dy)
    test.waitForIdleSync()
    test.runOnMainSync {
        assertEquals(listOf(start[0] + dx, start[1] + dy), button.screenPosition())
    }
    send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, dx, dy)
    // Accessibility event silence can precede the last animator frame. These gestures
    // cross the midpoint, so the return action appears only after the new side commits.
    val returnAction = if (dx < 0) R.id.overlay_move_right else R.id.overlay_move_left
    val deadline = SystemClock.uptimeMillis() + 5_000L
    var settled = false
    do {
        test.runOnMainSync {
            settled = if (cancel) button.screenPosition() == start
                else button.createAccessibilityNodeInfo().actionList.any { it.id == returnAction }
        }
        if (!settled) SystemClock.sleep(32)
    } while (!settled && SystemClock.uptimeMillis() < deadline)
    assertTrue("Bubble never settled after drag ($dx, $dy), cancel=$cancel", settled)
    test.waitForIdleSync()
}

internal fun View.visibleOverlayChildren(): Sequence<View> = sequence {
    if (isShown) {
        yield(this@visibleOverlayChildren)
        if (this@visibleOverlayChildren is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).visibleOverlayChildren())
        }
    }
}

/** Keep the API 35 overlay checks together, including real OCR and local, synthetic page changes. */
@RunWith(Suite::class)
@Suite.SuiteClasses(
    OverlayWindowCaptureTest::class,
    ComicControlsTest::class,
    ComicFramesTest::class,
    ComicImageOutputTest::class,
    ComicOcrTest::class,
    ComicOverlayTest::class,
    ComicScreenTest::class,
    PlayUpdateDialogTest::class,
)
class OverlayVisualCaptureTest

/** The overlay has a separate surface. A main-thread idle callback can precede its first frame. */
private fun captureWithBubble(button: View): Bitmap {
    val test = InstrumentationRegistry.getInstrumentation()
    test.uiAutomation.waitForIdle(300, 5_000)
    val box = android.graphics.Rect()
    test.runOnMainSync {
        val (x, y) = button.screenPosition()
        box.set(x, y, x + button.width, y + button.height)
    }
    val pixels = IntArray(box.width() * box.height())
    val deadline = SystemClock.uptimeMillis() + 3_000L
    do {
        val shot = checkNotNull(test.uiAutomation.takeScreenshot())
        val readable = if (shot.config == Bitmap.Config.HARDWARE)
            checkNotNull(shot.copy(Bitmap.Config.ARGB_8888, false)) else shot
        readable.getPixels(pixels, 0, box.width(), box.left, box.top, box.width(), box.height())
        if (readable !== shot) readable.recycle()
        if (pixels.count { it == OverlayColors.CARD } > pixels.size / 4 && pixels.any { it == OverlayColors.MINT }) {
            return shot
        }
        shot.recycle()
        SystemClock.sleep(80)
    } while (SystemClock.uptimeMillis() < deadline)
    error("Comic bubble did not appear at $box")
}

/** Save the app's translation screens alongside the API 35 overlay QA, outside the store set. */
internal fun captureTranslationUi(name: String, bubble: View? = null) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    check(context.packageName == "com.hebi.livetranslate.debug")
    require(name in setOf("duration", "comic", "images", "restart", "comic-bubble", "comic-menu"))
    instrumentation.waitForIdleSync()
    val shot = if (bubble == null) checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        else captureWithBubble(bubble)
    val file = File(context.getExternalFilesDir(null), "qa-translation-$name.png")
    try {
        file.outputStream().use { check(shot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally {
        shot.recycle()
    }
    val folder = "/sdcard/Download/hebi-overlay-captures"
    ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
        "cp /sdcard/Android/data/${context.packageName}/files/${file.name} $folder/"
    )).use { it.readBytes() }
}

/** Real WindowManager overlays with synthetic captions and comic text. No microphone, projection or network. */
@RunWith(AndroidJUnit4::class)
class OverlayWindowCaptureTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before fun allowDebugOverlay() {
        val context = instrumentation.targetContext
        assertEquals("com.hebi.livetranslate.debug", context.packageName)
        val permissionOutput = readShell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        assertTrue("Emulator overlay permission required: $permissionOutput", Settings.canDrawOverlays(context))
    }

    @Test fun earlyComicReadMatchesDirectOcrOfEachConfirmedPage() = runBlocking {
        fun page(language: String, text: String) = Bitmap.createBitmap(840, 480, Bitmap.Config.ARGB_8888).also {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 60f
                textLocale = Locale.forLanguageTag(language)
            }
            Canvas(it).apply {
                drawColor(Color.WHITE)
                drawText(text, 150f, 250f, paint)
            }
        }
        for ((language, text) in listOf("ja" to "こんにちは世界", "zh" to "今天天气很好", "en" to "Hello world")) {
            ComicOcr(language).use { ocr ->
                val sample = page(language, text)
                val baseline = try { ocr.read(sample) } finally { sample.recycle() }
                assertTrue(language, baseline.any { it.text.contains(text.take(3), ignoreCase = true) })
                for (initial in listOf(text, "15")) {
                    val first = page(language, initial)
                    val last = page(language, text)
                    try {
                        val motion = ComicMotion()
                        motion.update(intArrayOf(120), 0)
                        var now = 0L
                        val result = motion.readPage(
                            nowMs = { now },
                            capture = {
                                if (now == 0L) first.also { now = 130L } else last.also { now = 280L }
                            },
                            recognize = ocr::read,
                            samePixels = { a, b -> a.sameAs(b) },
                            release = Bitmap::recycle,
                        )
                        assertEquals(language, baseline, result)
                        assertTrue(first.isRecycled && last.isRecycled)
                    } finally {
                        if (!first.isRecycled) first.recycle()
                        if (!last.isRecycled) last.recycle()
                    }
                }
            }
        }
    }

    @Test fun overlappingComicSourcesKeepBothKoreanTranslationsVisible() {
        val first = ComicBlock("이리 와!", 150, 280, 210, 360)
        val second = first.copy(text = "잠깐만!")
        var overlay: ComicOverlay? = null
        try {
            activity.scenario.onActivity {
                val comic = ComicOverlay(instrumentation.targetContext)
                overlay = comic
                comic.show(listOf(first), 360, 640)
            }
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity {
                val comic = requireNotNull(overlay)
                val view = WindowInspector.getGlobalWindowViews().single {
                    (it.layoutParams as? WindowManager.LayoutParams)?.type ==
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                }
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val row = IntArray(view.width)
                fun countDarkText(blocks: List<ComicBlock>): Int {
                    comic.show(blocks, 360, 640)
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
                    val firstInk = countDarkText(listOf(first))
                    val secondInk = countDarkText(listOf(second))
                    assertTrue("Each translation must draw visible text", firstInk > 0 && secondInk > 0)
                    val combined = countDarkText(listOf(first, second))
                    // Moving a label can change rasterization slightly, but can't hide a line.
                    assertTrue("Lost ink: $combined of ${firstInk + secondInk}",
                        combined >= (firstInk + secondInk) * 0.95)
                } finally {
                    bitmap.recycle()
                }
            }
        } finally {
            activity.scenario.onActivity { overlay?.close() }
        }
    }

    @Test fun captureCompactExpandedAndMinimizedPopupStates() {
        val context = instrumentation.targetContext
        val output = File(context.getExternalFilesDir(null), "overlay-captures")
        assertTrue(output.isDirectory || output.mkdirs())

        val defaults = CaptionSettings()
        val prefs = MutableStateFlow(defaults)
        val settings = object : SettingsRepository {
            override val settingsFlow: Flow<CaptionSettings> = prefs
            override suspend fun update(transform: (CaptionSettings) -> CaptionSettings) {
                prefs.value = transform(prefs.value)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var controller: OverlayController? = null
        var stopCount = 0
        var reconnectCount = 0
        var pauseCount = 0
        var minimized = false
        lateinit var menuButton: View
        lateinit var menuPosition: List<Int>

        fun position(view: View) = IntArray(2).also(view::getLocationOnScreen).toList()

        fun assertFullyVisible(root: View, text: String) {
            val label = root.visibleOverlayChildren().filterIsInstance<TextView>().first { it.text.toString() == text }
            val visible = android.graphics.Rect()
            assertTrue(text, label.getLocalVisibleRect(visible) && visible.height() >= label.height - 1)
        }

        val active = OverlayUiState(
            status = RecognitionStatus.LISTENING, phase = CaptionPhase.PROCESSING, translating = true,
            remainingMinutes = 30,
            messages = listOf(OverlayCaptionMessage(1L, "", "이제 산을 넘어갑니다.", true, liveTranslation = true)),
            opacity = defaults.overlayOpacity,
            textSizeSp = defaults.textSizeSp,
            themeId = defaults.overlayThemeId,
            fontId = defaults.overlayFontId
        )
        val paused = active.copy(status = RecognitionStatus.PAUSED, phase = CaptionPhase.PAUSED,
            translating = false, controlsExpanded = true)
        val statuses = File(context.getExternalFilesDir(null), "overlay-status-captures")
        assertTrue(statuses.isDirectory || statuses.mkdirs())
        try {
            lateinit var backdrop: ImageView
            activity.scenario.onActivity { screen ->
                backdrop = screen.showSampleFrame()
                controller = OverlayController(
                    context = screen.applicationContext, scope = scope, settingsRepository = settings,
                    onPauseResume = {
                        pauseCount++
                        val next = if (pauseCount % 2 == 1) paused else active
                        controller!!.update(next.copy(controlsExpanded = false, minimized = minimized))
                    }, onClose = { stopCount++ }, onToggleMinimize = {},
                    onAcceptLanguageSuggestion = {}, onDismissLanguageSuggestion = {},
                    onReconnect = { reconnectCount++ },
                    uiStrings = { KoreanUiStrings.values }
                )
                controller!!.show(24, 420, 340, 160)
                controller!!.update(active)
            }
            for (light in listOf("light", "dark")) {
                for (percent in listOf(85, 92)) {
                    activity.scenario.onActivity {
                        backdrop.setColorFilter(if (light == "light") 0x22FFFFFF else 0x99000000.toInt())
                        controller!!.update(active.copy(opacity = percent / 100f))
                    }
                    capture(statuses, "popup-$light-$percent.png")
                }
            }
            activity.scenario.onActivity {
                backdrop.clearColorFilter()
                controller!!.update(active)
            }
            capture(output, "07-popup-compact.png")
            activity.scenario.onActivity {
                val pause = requireNotNull(visibleOverlayAction("자막 일시정지"))
                val panel = pause.parent.parent as View
                val labels = panel.visibleOverlayChildren().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                assertEquals(listOf("번역 중", "30분 남음", "이제 산을 넘어갑니다.", "일시정지", "메뉴"), labels)
                assertFullyVisible(panel, "30분 남음")
                assertFullyVisible(panel, "이제 산을 넘어갑니다.")
                assertTrue(pause.performClick())
                assertEquals(1, pauseCount)
                requireNotNull(visibleOverlayAction("일시정지됨"))
                controller!!.update(paused.copy(controlsExpanded = false, remainingMinutes = 29))
                requireNotNull(visibleOverlayAction("자동 종료까지 29분 남음"))
                assertTrue(panel.visibleOverlayChildren().filterIsInstance<TextView>().any {
                    it.text.toString() == "이제 산을 넘어갑니다."
                })
            }
            capture(statuses, "13-popup-paused.png")
            activity.scenario.onActivity {
                val resume = requireNotNull(visibleOverlayAction("자막 다시 시작")) as TextView
                assertEquals("재개", resume.text.toString())
                assertTrue(resume.performClick())
                assertEquals(2, pauseCount)
                val pause = requireNotNull(visibleOverlayAction("자막 일시정지"))
                menuButton = requireNotNull(visibleOverlayAction("자막 조작 펼치기"))
                menuPosition = position(menuButton)
                val surface = (pause.parent.parent as View).background as GradientDrawable
                assertEquals(0, stopCount)
                assertEquals(null, visibleOverlayAction("번역 종료"))
                assertEquals(null, visibleOverlayAction("자막 조작 접기"))
                val resize = requireNotNull(visibleOverlayAction("끌어서 자막 창 크기 조절"))
                val minTarget = (pause.resources.displayMetrics.density * 48).roundToInt()
                for (button in listOf(pause, menuButton, resize)) {
                    assertTrue(button.width >= minTarget && button.height >= minTarget)
                }
                assertTrue(resize.createAccessibilityNodeInfo().actionList.any {
                    it.label == "자막 창 크게"
                })
                for (opacity in listOf(0.85f, 0.92f)) {
                    controller!!.update(active.copy(opacity = opacity))
                    assertEquals((opacity * 255).roundToInt(), Color.alpha(requireNotNull(surface.color).defaultColor))
                }
                assertTrue(menuButton.performClick())
                assertTrue(prefs.value.overlayControlsExpanded)
                controller!!.update(paused)
            }
            capture(output, "08-popup-expanded.png")
            activity.scenario.onActivity {
                val collapse = requireNotNull(visibleOverlayAction("자막 조작 접기"))
                assertSame(menuButton, collapse)
                assertEquals(menuPosition, position(collapse))
                assertEquals("메뉴 닫기", (collapse as TextView).text.toString())
                assertEquals(null, visibleOverlayAction("자막 조작 펼치기"))
                requireNotNull(visibleOverlayAction("끌어서 자막 창 크기 조절"))
                val resume = requireNotNull(visibleOverlayAction("자막 다시 시작"))
                assertEquals(menuPosition[1], position(resume)[1])
                assertTrue(collapse.performClick())
                assertFalse(prefs.value.overlayControlsExpanded)
                assertSame(menuButton, visibleOverlayAction("자막 조작 펼치기"))
                assertTrue(menuButton.performClick())
                assertEquals(null, visibleOverlayAction("원문 표시"))
                val focus = requireNotNull(visibleOverlayAction("시청 집중 모드 켜기")) as Switch
                val list = requireNotNull(visibleOverlayAction("자막 목록으로 전환")) as TextView
                val minimize = requireNotNull(visibleOverlayAction("자막 접기")) as TextView
                val stop = requireNotNull(visibleOverlayAction("번역 종료")) as TextView
                for (action in listOf(focus, list, minimize, stop)) {
                    val minTarget = (action.resources.displayMetrics.density * 48).roundToInt()
                    assertTrue(action.contentDescription.toString(), action.width >= minTarget && action.height >= minTarget)
                }
                assertEquals("집중 모드", focus.text.toString())
                assertEquals("자막 목록", list.text.toString())
                assertTrue(listOf(focus, list, minimize).zipWithNext().all { (a, b) ->
                    position(a)[1] < position(b)[1]
                })
                assertEquals(position(minimize)[1], position(stop)[1])
                assertTrue(position(minimize)[0] < position(stop)[0])
                assertTrue(Color.red(stop.currentTextColor) > Color.green(stop.currentTextColor))
                requireNotNull(visibleOverlayAction("일시정지됨"))
                assertFalse(focus.isChecked)
                assertTrue(focus.createAccessibilityNodeInfo().isCheckable)
                assertTrue(focus.performClick())
                assertTrue(focus.isChecked)
                assertTrue(list.performClick())
                assertEquals("최근 자막", list.text.toString())
                assertTrue(list.performClick())
                assertEquals("자막 목록", list.text.toString())
                assertEquals(null, visibleOverlayAction("집중 모드에서 원문 숨김"))
                controller!!.update(active.copy(statusDetail = "연결 복구 중"))
            }
            capture(statuses, "10-popup-recovery.png")
            activity.scenario.onActivity {
                val badge = requireNotNull(visibleOverlayAction("다시 연결 중"))
                assertTrue(badge.visibleOverlayChildren().any { it is ProgressBar && it.isIndeterminate })
                assertTrue(badge.rootView.visibleOverlayChildren().filterIsInstance<TextView>().any {
                    it.text.toString() == "이제 산을 넘어갑니다."
                })
                assertEquals(null, visibleOverlayAction("번역 중"))
                controller!!.update(active.copy(statusDetail = CAPTION_RESPONSE_WAIT, canReconnect = true,
                    originalText = "", translatedText = "", messages = emptyList()))
            }
            capture(statuses, "popup-empty-response.png")
            activity.scenario.onActivity {
                val retry = requireNotNull(visibleOverlayAction("자막 다시 연결"))
                assertFullyVisible(retry.rootView, "소리는 감지됐어요.\n다시 연결한 뒤 대사를 재생하세요.")
                controller!!.update(active.copy(statusDetail = CAPTION_RESPONSE_WAIT, canReconnect = true))
            }
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity {
                val retry = requireNotNull(visibleOverlayAction("자막 다시 연결"))
                assertFullyVisible(retry.rootView, "다시 연결")
                assertFullyVisible(retry.rootView, "이제 산을 넘어갑니다.")
                requireNotNull(visibleOverlayAction("자막 응답 지연"))
                assertEquals(0, reconnectCount)
                assertTrue(retry.performClick())
                assertEquals(1, reconnectCount)
                controller!!.update(active.copy(statusDetail = "재생 소리 대기 중"))
                assertEquals(null, visibleOverlayAction("자막 다시 연결"))
            }
            capture(statuses, "11-popup-silence.png")
            activity.scenario.onActivity {
                val badge = requireNotNull(visibleOverlayAction("재생 소리 대기 중"))
                assertFalse(badge.visibleOverlayChildren().any { it is ProgressBar })
                assertFullyVisible(badge.rootView, "이제 산을 넘어갑니다.")
                val help = "다른 앱에서 영상을 재생해 보세요. 소리 캡처가 제한되면 자막이 나오지 않습니다."
                assertEquals(null, visibleOverlayAction(help))
                assertTrue(requireNotNull(visibleOverlayAction("음성 인식 도움말")).performClick())
                requireNotNull(visibleOverlayAction(help))
                controller!!.update(active)
                assertEquals(null, visibleOverlayAction(help))
                assertEquals(null, visibleOverlayAction("음성 인식 도움말"))
                assertEquals(null, visibleOverlayAction("재생 소리 대기 중"))
                controller!!.update(active.copy(messages = emptyList(), statusDetail = "재생 소리 대기 중"))
                assertTrue(badge.rootView.visibleOverlayChildren().filterIsInstance<TextView>().any {
                    it.text.toString() == "영상 음량을 확인하세요\n일부 앱은 소리 캡처를 막습니다"
                })
            }
            capture(statuses, "12-popup-waiting.png")
            activity.scenario.onActivity {
                val badge = requireNotNull(visibleOverlayAction("재생 소리 대기 중"))
                assertFullyVisible(badge.rootView, "영상 음량을 확인하세요\n일부 앱은 소리 캡처를 막습니다")
                val help = requireNotNull(visibleOverlayAction("음성 인식 도움말"))
                val density = badge.resources.displayMetrics.density
                val target = (48 * density).roundToInt()
                val room = position(menuButton)[1] - position(help)[1] - help.height
                assertTrue("Waiting caption has only $room px", room >= (72 * density).roundToInt() - 1)
                for (action in listOf(help, menuButton, requireNotNull(visibleOverlayAction("자막 일시정지")))) {
                    assertTrue(action.width >= target && action.height >= target)
                }
                prefs.value = prefs.value.copy(overlayY = Int.MAX_VALUE, overlayWidthDp = 220)
                controller!!.update(active)
            }
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity {
                assertSame(menuButton, visibleOverlayAction("자막 조작 펼치기"))
                menuPosition = position(menuButton)
                assertTrue(menuButton.performClick())
            }
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity {
                val collapse = requireNotNull(visibleOverlayAction("자막 조작 접기"))
                assertSame(menuButton, collapse)
                assertEquals(menuPosition, position(collapse))
                val stop = requireNotNull(visibleOverlayAction("번역 종료"))
                assertTrue("The menu should open above the action row at the bottom", position(stop)[1] < menuPosition[1])
                val visible = android.graphics.Rect()
                assertTrue(stop.getLocalVisibleRect(visible) && visible.height() >= stop.height - 1)
                assertTrue(collapse.performClick())
                assertFalse(prefs.value.overlayControlsExpanded)
                assertSame(menuButton, visibleOverlayAction("자막 조작 펼치기"))
                prefs.value = prefs.value.copy(overlayY = defaults.overlayY, overlayWidthDp = defaults.overlayWidthDp)
                minimized = true
                controller!!.update(active.copy(controlsExpanded = true, minimized = true))
            }
            capture(output, "09-popup-minimized.png")
            activity.scenario.onActivity {
                requireNotNull(visibleOverlayAction("자막 창 이동"))
                requireNotNull(visibleOverlayAction("자막 다시 펼치기"))
                val pause = requireNotNull(visibleOverlayAction("자막 일시정지")) as TextView
                assertEquals("일시정지", pause.text.toString())
                val minTarget = (pause.resources.displayMetrics.density * 48).roundToInt()
                assertTrue(pause.width >= minTarget && pause.height >= minTarget)
                assertTrue(pause.performClick())
                val resume = requireNotNull(visibleOverlayAction("자막 다시 시작")) as TextView
                assertEquals("재개", resume.text.toString())
                assertTrue(resume.performClick())
                assertEquals(4, pauseCount)
                val stop = requireNotNull(visibleOverlayAction("번역 종료 후 자막 창 닫기"))
                val downAt = SystemClock.uptimeMillis()
                for (event in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
                    val x = if (event == MotionEvent.ACTION_DOWN) 1f else stop.width.toFloat() - 1f
                    val touch = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), event, x, 1f, 0)
                    try { stop.dispatchTouchEvent(touch) } finally { touch.recycle() }
                }
                assertEquals(0, stopCount)
                prefs.value = prefs.value.copy(overlayWidthDp = 220)
            }
            capture(statuses, "14-popup-narrow.png")
            activity.scenario.onActivity {
                val names = listOf("자막 일시정지", "자막 다시 펼치기", "번역 종료 후 자막 창 닫기")
                for (name in names) {
                    val action = requireNotNull(visibleOverlayAction(name)) as TextView
                    val minTarget = (action.resources.displayMetrics.density * 48).roundToInt()
                    assertTrue(name, action.width >= minTarget && action.height >= minTarget)
                    assertTrue(name, action.paint.measureText(action.text.toString()) <=
                        action.width - action.compoundPaddingLeft - action.compoundPaddingRight + 1)
                }
                controller!!.update(active.copy(minimized = true, stopping = true))
                assertFalse(requireNotNull(visibleOverlayAction("자막 일시정지")).isEnabled)
                val disabledStop = requireNotNull(visibleOverlayAction("번역 종료 후 자막 창 닫기"))
                assertFalse(disabledStop.isEnabled)
                assertFalse(disabledStop.performClick())
                assertEquals(0, stopCount)
            }
            readShell("mkdir -p /sdcard/Download/hebi-overlay-captures")
            readShell("cp -R /sdcard/Android/data/${context.packageName}/files/overlay-captures/. " +
                "/sdcard/Download/hebi-overlay-captures/")
            // captureTranslationUi exports separate QA screenshots into this shared directory.
            val exported = readShell("ls -1 /sdcard/Download/hebi-overlay-captures")
                .lineSequence().filter { it.isNotBlank() }
                .filterNot { it.startsWith("qa-translation-") && it.endsWith(".png") }.toSet()
            assertEquals(setOf("07-popup-compact.png", "08-popup-expanded.png", "09-popup-minimized.png"), exported)
            assertFalse(File(output, "07-popup-compact.png").readBytes().contentEquals(
                File(output, "08-popup-expanded.png").readBytes()))
            assertFalse(File(output, "08-popup-expanded.png").readBytes().contentEquals(
                File(output, "09-popup-minimized.png").readBytes()))
        } finally {
            activity.scenario.onActivity { controller?.hide() }
            scope.cancel()
        }
    }

    private fun readShell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)
        ).bufferedReader().use { it.readText() }

    private fun capture(directory: File, name: String) {
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(1_000, 10_000)
        SystemClock.sleep(450)
        val shot = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) {
            "Android did not return a screenshot"
        }
        try {
            assertEquals(1080, shot.width)
            assertEquals(1920, shot.height)
            File(directory, name).outputStream().use { out ->
                assertTrue(shot.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            shot.recycle()
        }
    }
}
