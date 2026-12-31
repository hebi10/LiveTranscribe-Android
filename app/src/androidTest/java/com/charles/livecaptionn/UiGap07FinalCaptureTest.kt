package com.charles.livecaptionn

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Instrumented idle Android UI only. No models, real translation or physical fold tested. */
@RunWith(AndroidJUnit4::class)
class UiGap07FinalCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private data class Variant(
        val width: Int, val height: Int, val density: Int,
        val fontScale: Float, val dark: Boolean
    )

    private val variants = mapOf(
        "phone-light" to Variant(1080, 1920, 420, 1f, false),
        "phone-dark" to Variant(1080, 1920, 420, 1f, true),
        "compact-light160" to Variant(840, 1480, 420, 1.6f, false),
        "compact-dark160" to Variant(840, 1480, 420, 1.6f, true),
        "landscape-light" to Variant(1920, 1080, 420, 1f, false),
        "landscape-dark" to Variant(1920, 1080, 420, 1f, true),
        "tablet-light" to Variant(1600, 2560, 320, 1f, false),
        "tablet-dark" to Variant(1600, 2560, 320, 1f, true),
        "fold-cover-light" to Variant(904, 2268, 420, 1f, false),
        "fold-expanded-dark" to Variant(1768, 2208, 360, 1f, true)
    )

    @Test fun verifyAndCaptureHomeSettingsHistoryToolsAndCaptionPreview() {
        val arguments = InstrumentationRegistry.getArguments()
        val name = requireNotNull(arguments.getString("qaVariant"))
        val expected = requireNotNull(variants[name]) { "Unexpected UI-GAP-07 variant: $name" }
        val requestedApi = requireNotNull(arguments.getString("qaApi")).toInt()
        val context = instrumentation.targetContext

        assertEquals("com.hebi.livetranslate.debug", context.packageName)
        assertEquals(requestedApi, Build.VERSION.SDK_INT)
        val actualConfiguration = compose.activity.resources.configuration
        assertTrue("Font scale mismatch: " + expected.fontScale + " != " + actualConfiguration.fontScale,
            abs(expected.fontScale - actualConfiguration.fontScale) < 0.08f)
        assertEquals("Display density mismatch", expected.density, actualConfiguration.densityDpi)
        val actualDark = (actualConfiguration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        assertEquals("Emulator system theme mismatch", expected.dark, actualDark)

        val folder = File(context.getExternalFilesDir(null), "ui-gap-07")
        assertTrue(folder.isDirectory || folder.mkdirs())
        val captures = mutableListOf<String>()
        fun take(screen: String) {
            val fileName = "qa-07-$name-$screen.png"
            capture(folder, fileName, expected)
            captures.add(fileName)
        }

        awaitVisibleHome(name)
        compose.onNodeWithText("실시간 영상 번역").assertIsDisplayed()
        compose.onNodeWithText("자막 시작").assertIsDisplayed()

        // App theme defaults to DARK; toggling Android night mode alone is not a UI theme test.
        compose.onNodeWithContentDescription("설정").performClick()
        compose.onNodeWithText("자막과 화면 테마").performScrollTo().performClick()
        val appThemeLabel = if (expected.dark) "다크" else "라이트"
        compose.onNodeWithText(appThemeLabel).performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 15_000) {
            runCatching { compose.onNodeWithText(appThemeLabel).assertIsSelected() }.isSuccess
        }
        compose.onNodeWithText(appThemeLabel).assertIsSelected()
        compose.onNodeWithContentDescription("뒤로 가기").performClick()
        compose.onNodeWithContentDescription("뒤로 가기").performClick()
        // A node with a full accessibility label can still show an ellipsis on a 320dp display.
        val titleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("실시간 영상 번역")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(titleLayouts) }
        assertTrue("The complete app title must be visible in $name", titleLayouts.isNotEmpty() &&
            titleLayouts.all { layout ->
                !layout.hasVisualOverflow && (0 until layout.lineCount).none { layout.isLineEllipsized(it) }
            })
        assertTrue("The title must not leave an isolated final syllable in $name",
            titleLayouts.all { it.lineCount == 1 })
        for (tab in listOf("영상 번역", "만화 번역")) {
            val tabLayouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(tab, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(tabLayouts) }
            val details = tabLayouts.joinToString { layout ->
                "${layout.size}, lines=${layout.lineCount}, width=${layout.didOverflowWidth}, height=${layout.didOverflowHeight}"
            }
            assertTrue("The complete tab label must fit in $name ($tab, $details)",
                tabLayouts.isNotEmpty() && tabLayouts.all {
                    it.lineCount == 1 && !it.hasVisualOverflow && !it.isLineEllipsized(0)
                })
        }
        for (label in listOf("원문 자막", "한국어 번역", "동영상 음성", "마이크", "분할", "팝업", "버블")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("The home choice must fit on a single line in $name ($label)", layouts.isNotEmpty() &&
                layouts.all { it.lineCount == 1 && !it.isLineEllipsized(0) })
        }
        if (name.startsWith("compact-")) {
            val layouts = mutableListOf<TextLayoutResult>()
            val summary = compose.onNodeWithText("자동 감지 · 온라인", substring = true, useUnmergedTree = true)
            summary.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val visibleHeight = summary.fetchSemanticsNode().boundsInRoot.height
            val sizes = layouts.joinToString { layout ->
                "${layout.size}, lines=${layout.lineCount}, width=${layout.didOverflowWidth}, height=${layout.didOverflowHeight}"
            }
            assertTrue("Show the entire settings summary above the start button in $name ($sizes, visible=$visibleHeight)",
                layouts.isNotEmpty() && layouts.all { !it.hasVisualOverflow && it.size.height <= visibleHeight + 1f })
        }
        take("home")

        compose.onNodeWithContentDescription("설정").performClick()
        compose.onNodeWithText("개인정보처리방침 (외부 브라우저)")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("저장된 번역 기록 관리").assertExists()
        compose.onNodeWithText("이 기기에만 저장").assertDoesNotExist()
        compose.onNodeWithText("개인 API 키", substring = true).assertDoesNotExist()
        take("settings")
        if (!BuildConfig.GMA_ADS_ENABLED) {
            compose.onNodeWithText("기존 구독 확인·관리").performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithText("이 버전에는 광고가 없습니다. 기존 구독은 자동으로 취소되지 않습니다.")
                .performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("홈 화면의 광고를 제거합니다.", substring = true).assertDoesNotExist()
            compose.onNodeWithText("구매 내역 다시 확인").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("구독 관리와 취소는", substring = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("뒤로 가기").performClick()
        }
        compose.onNodeWithText("자막과 화면 테마").performScrollTo().performClick()
        compose.onNodeWithText(appThemeLabel).performScrollTo().assertIsSelected()
        compose.onNodeWithContentDescription("뒤로 가기").performClick()
        compose.onNodeWithContentDescription("뒤로 가기").performClick()

        compose.onNodeWithContentDescription("번역 기록").performClick()
        // A compact viewport may compose the empty state only after scrolling the list.
        // Wait for the async database read as well as the first layout.
        val emptyHistory = "저장된 기록이 없습니다"
        compose.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(emptyHistory))
                compose.onNodeWithText(emptyHistory).assertIsDisplayed()
            }.isSuccess
        }
        compose.onNodeWithText(emptyHistory).assertIsDisplayed()
        take("history")

        compose.activityRule.scenario.onActivity {
            it.onBackPressedDispatcher.onBackPressed()
        }
        compose.onNodeWithContentDescription("설정").performClick()
        compose.onNodeWithText("사용자 용어집 · 자막 프리셋").performScrollTo().performClick()
        compose.onNodeWithText("용어집·자막 프리셋").assertIsDisplayed()
        compose.onNodeWithText("용어 추가").performScrollTo().assertIsDisplayed()
        take("caption-tools")

        compose.activityRule.scenario.onActivity {
            it.onBackPressedDispatcher.onBackPressed()
        }
        compose.onNodeWithContentDescription("뒤로 가기").performClick()
        compose.onNodeWithText("분할").performScrollTo().performClick()
        compose.onNodeWithText("세부 설정").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithText("분할 자막 화면 열기").fetchSemanticsNodes().isNotEmpty()
        }
        // Opening details should reveal the first controls even when the panel exceeds the window.
        compose.onNodeWithText("음성 언어").assertIsDisplayed()
        compose.onNodeWithText("오프라인").assertDoesNotExist()
        compose.onNodeWithText("모델 다운로드", substring = true).assertDoesNotExist()
        compose.onNodeWithText("개인 API 키", substring = true).assertDoesNotExist()
        compose.onNodeWithText("분할 자막 화면 열기").performScrollTo().performClick()
        compose.onNodeWithText("분할 자막").assertIsDisplayed()
        take("caption-preview")

        if (expected.fontScale > 1f) {
            val pickerLayouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText("함께 볼 앱 선택", useUnmergedTree = true)
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(pickerLayouts) }
            val layoutDetails = pickerLayouts.joinToString { layout ->
                "${layout.size}, lines=${layout.lineCount}, overflow=${layout.hasVisualOverflow}, " +
                    "ellipsis=${layout.isLineEllipsized(0)}"
            }
            assertTrue("The app picker must fit on one line in $name ($layoutDetails)",
                pickerLayouts.isNotEmpty() && pickerLayouts.all {
                    it.lineCount == 1 && !it.hasVisualOverflow && !it.isLineEllipsized(0)
                })
            compose.onNodeWithText("함께 볼 앱 선택").performClick()
            if (requestedApi >= 32) {
                compose.onNodeWithText("영상 앱을 옆 창으로 엽니다.", substring = true).assertIsDisplayed()
                compose.onNodeWithText("닫기").performClick()
            } else {
                compose.onNodeWithText("분할 화면 안내").assertIsDisplayed()
                compose.onNodeWithText("확인").performClick()
            }
            compose.onNodeWithText("분할 자막").assertIsDisplayed()
        }

        if (name == "phone-dark") {
            // An explicit notification action must leave nested settings, unlike ordinary Back.
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithContentDescription("설정").performClick()
            compose.onNodeWithText("자막과 화면 테마").performScrollTo().performClick()
            compose.onNodeWithText(appThemeLabel).performScrollTo().assertIsSelected()
            compose.activityRule.scenario.onActivity { activity ->
                // ActivityScenario tracks the original launch filter through teardown.
                // Dispatch the new home request while preserving MAIN and LAUNCHER.
                instrumentation.callActivityOnNewIntent(
                    activity, Intent(activity.intent).putExtra(MainActivity.EXTRA_OPEN_MAIN, true)
                )
            }
            compose.waitUntil(timeoutMillis = 10_000) {
                runCatching { compose.onNodeWithText("실시간 영상 번역").assertIsDisplayed() }.isSuccess
            }
            compose.onNodeWithText("자막 시작").assertIsDisplayed()
        }

        val manifest = JSONObject().apply {
            put("variant", name)
            put("sourceRevision", arguments.getString("qaRevision", "local"))
            put("applicationId", context.packageName)
            put("apiLevel", requestedApi)
            put("device", Build.MODEL)
            put("width", expected.width)
            put("height", expected.height)
            put("densityDpi", actualConfiguration.densityDpi)
            put("fontScale", actualConfiguration.fontScale.toDouble())
            put("nightMode", if (actualDark) "dark" else "light")
            put("appThemeMode", if (expected.dark) "DARK" else "LIGHT")
            put("screenshots", JSONArray(captures))
            put("simulatedFoldSizeOnly", name.startsWith("fold-"))
            put("physicalFoldVerified", false)
            put("offlineInferenceVerified", false)
            put("scope", "Real emulator idle UI only; no physical fold, model install, speech recognition or translation.")
        }
        val manifestName = "qa-manifest-$name.json"
        File(folder, manifestName).writeText(manifest.toString(2), Charsets.UTF_8)
        readShell("mkdir -p /sdcard/Download/hebi-ui-gap-07-captures")
        readShell("cp -R /sdcard/Android/data/" + context.packageName + "/files/ui-gap-07/. " +
            "/sdcard/Download/hebi-ui-gap-07-captures/")
        val exported = readShell("ls -1 /sdcard/Download/hebi-ui-gap-07-captures")
            .lineSequence().filter { it.isNotBlank() }.toSet()
        assertTrue("Capture evidence not exported", exported.containsAll(captures + manifestName))
    }

    private fun awaitVisibleHome(name: String) {
        // Android 10 reboots to persist dark mode. A resumed activity may have
        // semantics before the window is actually on screen. Wake only that AVD.
        val context = instrumentation.targetContext
        val power = checkNotNull(context.getSystemService(PowerManager::class.java))
        val keyguard = checkNotNull(context.getSystemService(android.app.KeyguardManager::class.java))
        val deadline = SystemClock.uptimeMillis() + 15_000L
        val afterReboot = Build.VERSION.SDK_INT == 29 && name == "compact-dark160"
        if (afterReboot) {
            android.util.Log.i("UiGap07Fixture",
                "interactive=${power.isInteractive}, locked=${keyguard.isKeyguardLocked}")
            if (!power.isInteractive && readShell("getprop ro.kernel.qemu").trim() == "1") {
                readShell("input keyevent KEYCODE_WAKEUP")
            }
        }
        val title = compose.onNodeWithText("실시간 영상 번역")
        var focused = false
        var visible = false
        do {
            compose.activityRule.scenario.onActivity {
                val decor = it.window.decorView
                focused = decor.hasWindowFocus()
                visible = decor.isShown && decor.getGlobalVisibleRect(android.graphics.Rect())
            }
            if (power.isInteractive && !keyguard.isKeyguardLocked && focused && visible) {
                try {
                    title.assertIsDisplayed()
                    return
                } catch (_: AssertionError) {
                    // Wait for the first frame, then surface the actual assertion on failure.
                }
            }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        assertTrue("Home window unavailable ($name, interactive=${power.isInteractive}, " +
            "locked=${keyguard.isKeyguardLocked}, focused=$focused, visible=$visible)",
            power.isInteractive && !keyguard.isKeyguardLocked && focused && visible)
        title.assertIsDisplayed()
    }

    private fun capture(folder: File, name: String, variant: Variant) {
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(1_000, 10_000)
        Thread.sleep(350)
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            assertEquals(variant.width, screenshot.width)
            assertEquals(variant.height, screenshot.height)
            File(folder, name).outputStream().use { stream ->
                assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
        } finally {
            screenshot.recycle()
        }
    }

    private fun readShell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)
        ).bufferedReader().use { it.readText() }
}
