package com.charles.livecaptionn

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.data.SettingsRepository
import com.charles.livecaptionn.overlay.OverlayController
import com.charles.livecaptionn.overlay.OverlayUiState
import com.charles.livecaptionn.service.CaptionPhase
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.ui.l10n.KoreanUiStrings
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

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

/** Real WindowManager overlay with no audio capture or fabricated translated text. */
@RunWith(AndroidJUnit4::class)
class OverlayVisualCaptureTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun captureCompactExpandedAndMinimizedPopupStates() {
        val context = instrumentation.targetContext
        assertEquals("com.hebi.livetranslate.debug", context.packageName)
        val output = File(context.getExternalFilesDir(null), "overlay-captures")
        assertTrue(output.isDirectory || output.mkdirs())
        val permissionOutput = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(
                "appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        ).bufferedReader().use { it.readText() }
        assertTrue("Emulator overlay permission required: $permissionOutput", Settings.canDrawOverlays(context))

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
        val idle = OverlayUiState(
            phase = CaptionPhase.WAITING,
            opacity = defaults.overlayOpacity,
            showOriginal = defaults.showOriginal,
            textSizeSp = defaults.textSizeSp,
            themeId = defaults.overlayThemeId,
            fontId = defaults.overlayFontId
        )
        try {
            activity.scenario.onActivity { screen ->
                controller = OverlayController(
                    context = screen.applicationContext, scope = scope, settingsRepository = settings,
                    onPauseResume = {}, onClose = { stopCount++ }, onToggleMinimize = {},
                    onAcceptLanguageSuggestion = {}, onDismissLanguageSuggestion = {},
                    uiStrings = { KoreanUiStrings.values }
                )
                controller!!.show(24, 420, 340, 160)
                controller!!.update(idle)
            }
            capture(output, "07-popup-compact.png")
            activity.scenario.onActivity {
                val pause = requireNotNull(visibleOverlayAction("자막 일시정지"))
                val header = pause.parent as View
                val panel = header.parent as View
                val chrome = header.background as ColorDrawable
                val surface = panel.background as GradientDrawable
                for (opacity in listOf(0.85f, 0.92f)) {
                    controller!!.update(idle.copy(opacity = opacity))
                    assertEquals((opacity * 255).roundToInt(), Color.alpha(requireNotNull(surface.color).defaultColor))
                    assertEquals(255, Color.alpha(chrome.color))
                }
                controller!!.update(idle.copy(controlsExpanded = true))
            }
            capture(output, "08-popup-expanded.png")
            activity.scenario.onActivity {
                for (description in listOf("자막 접기", "번역 종료", "자막 목록으로 전환", "원문 표시", "시청 집중 모드 켜기")) {
                    val action = requireNotNull(visibleOverlayAction(description)) { description }
                    val minTarget = (action.resources.displayMetrics.density * 48).roundToInt()
                    assertTrue(description, action.width >= minTarget && action.height >= minTarget)
                }
                controller!!.update(idle.copy(controlsExpanded = true, minimized = true))
            }
            capture(output, "09-popup-minimized.png")
            activity.scenario.onActivity {
                requireNotNull(visibleOverlayAction("자막 창 이동"))
                requireNotNull(visibleOverlayAction("자막 다시 펼치기"))
                val stop = requireNotNull(visibleOverlayAction("번역 종료 후 자막 창 닫기"))
                val downAt = SystemClock.uptimeMillis()
                for (event in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
                    val x = if (event == MotionEvent.ACTION_DOWN) 1f else stop.width.toFloat() - 1f
                    val touch = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), event, x, 1f, 0)
                    try { stop.dispatchTouchEvent(touch) } finally { touch.recycle() }
                }
                assertEquals(0, stopCount)
            }
            readShell("mkdir -p /sdcard/Download/hebi-overlay-captures")
            readShell("cp -R /sdcard/Android/data/${context.packageName}/files/overlay-captures/. " +
                "/sdcard/Download/hebi-overlay-captures/")
            val exported = readShell("ls -1 /sdcard/Download/hebi-overlay-captures")
                .lineSequence().filter { it.isNotBlank() }.toSet()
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
