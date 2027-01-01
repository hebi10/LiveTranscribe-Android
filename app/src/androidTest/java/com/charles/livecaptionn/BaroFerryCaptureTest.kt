package com.charles.livecaptionn

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.SystemClock
import android.provider.Settings
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.data.SettingsRepository
import com.charles.livecaptionn.overlay.BubbleOverlayController
import com.charles.livecaptionn.overlay.OverlayController
import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.service.applyDirectCaption
import com.charles.livecaptionn.service.buildOverlayUiState
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.speech.RecognitionStatus
import com.charles.livecaptionn.ui.l10n.KoreanUiStrings
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Guide captures using the production caption windows and fixed local translation examples. */
@RunWith(AndroidJUnit4::class)
class BaroFerryCaptureTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val run = InstrumentationRegistry.getInstrumentation()

    @Test fun captureFerryPopupAndMicrophoneBubble() {
        val app = run.targetContext
        check(BuildConfig.DEBUG && app.packageName == "com.hebi.livetranslate.debug")
        check(Settings.canDrawOverlays(app)) { "Allow the debug app to display overlays before capture" }
        val metrics = app.resources.displayMetrics
        assertEquals(420, metrics.densityDpi)
        val widthDp = 376
        val video = CaptionSettings(
            audioSource = AudioSource.SYSTEM,
            captionPlacement = CaptionPlacement.POPUP,
            overlayWidthDp = widthDp,
            overlayHeightDp = 156,
            overlayX = (1080 - (widthDp * metrics.density).roundToInt()) / 2,
            overlayY = 1134,
            textSizeSp = 27f,
        )
        val mic = CaptionSettings(
            audioSource = AudioSource.MIC,
            captionPlacement = CaptionPlacement.BUBBLE,
            bubbleY = 1232,
            bubbleTextSizeSp = 20f,
        )
        val settings = object : SettingsRepository {
            override val settingsFlow = MutableStateFlow(video)
            override suspend fun update(transform: (CaptionSettings) -> CaptionSettings) {
                settingsFlow.value = transform(settingsFlow.value)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val background = run.context.assets.open("baro-ferry.png").use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        // The relay returns the Korean line alone for both audio sources.
        val ferryLine = "마지막 배는 6시에 떠나요." // The last ferry leaves at six.
        val micLine = "표 두 장 주세요." // Two tickets, please.
        var popup: OverlayController? = null
        var bubble: BubbleOverlayController? = null
        var backdrop: ImageView? = null
        try {
            activity.scenario.onActivity { host ->
                WindowCompat.setDecorFitsSystemWindows(host.window, false)
                WindowCompat.getInsetsController(host.window, host.window.decorView)
                    .hide(WindowInsetsCompat.Type.systemBars())
                backdrop = ImageView(host).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(background)
                    host.addContentView(this, ViewGroup.LayoutParams(-1, -1))
                }
                popup = OverlayController(
                    context = app, scope = scope, settingsRepository = settings,
                    onPauseResume = {}, onClose = {}, onToggleMinimize = {},
                    onAcceptLanguageSuggestion = {}, onDismissLanguageSuggestion = {},
                    uiStrings = { KoreanUiStrings.values },
                ).also {
                    it.show(video.overlayX, video.overlayY, video.overlayWidthDp, video.overlayHeightDp)
                    it.update(example(video, ferryLine))
                }
            }
            capture("baro-ferry.png", "자막 일시정지", ferryLine)
            activity.scenario.onActivity {
                popup?.hide()
                popup = null
                settings.settingsFlow.value = mic
                bubble = BubbleOverlayController(app, scope, settings, onPauseResume = {}, onStop = {}).also {
                    it.show(mic)
                    it.update(example(mic, micLine), mic)
                }
            }
            capture("baro-mic.png", "이 자막 숨기기", micLine)
        } finally {
            activity.scenario.onActivity {
                popup?.hide()
                bubble?.hide()
                backdrop?.setImageDrawable(null)
            }
            scope.cancel()
            background.recycle()
        }
    }

    private fun example(settings: CaptionSettings, korean: String) = buildOverlayUiState(
        applyDirectCaption(
            CaptionRuntimeState(
                running = true, translating = true, status = RecognitionStatus.LISTENING,
                sessionPlacement = settings.captionPlacement, captionTask = settings.task,
                remainingMinutes = settings.duration.minutes,
            ),
            lineId = 1L, text = korean, isFinal = true,
        ),
        settings,
    )

    private fun capture(name: String, action: String, expected: String) {
        run.waitForIdleSync()
        run.uiAutomation.waitForIdle(350, 5_000)
        run.runOnMainSync {
            val window = requireNotNull(visibleOverlayAction(action)).rootView
            val line = window.visibleOverlayChildren().filterIsInstance<TextView>()
                .single { it.text.toString() == expected }
            val bounds = Rect()
            assertTrue(line.getLocalVisibleRect(bounds))
            assertTrue(bounds.height() >= line.height - 1)
            assertEquals(1, line.lineCount)
            val center = line.screenPosition()[1] + line.height / 2
            assertTrue("Caption must stay on the water", center in 1152..1420)
        }
        // The overlay has its own WindowManager surface.
        SystemClock.sleep(350)
        val shot = requireNotNull(run.uiAutomation.takeScreenshot())
        try {
            assertEquals(1080, shot.width)
            assertEquals(1920, shot.height)
            val folder = checkNotNull(run.targetContext.getExternalFilesDir(null))
            File(folder, name).outputStream().use { out ->
                assertTrue(shot.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            shot.recycle()
        }
    }
}
