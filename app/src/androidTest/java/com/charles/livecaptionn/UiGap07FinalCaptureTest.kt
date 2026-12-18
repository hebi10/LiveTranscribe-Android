package com.charles.livecaptionn

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

        compose.waitUntil(timeoutMillis = 15_000) {
            runCatching { compose.onNodeWithText("실시간 영상 번역").assertIsDisplayed() }.isSuccess
        }
        compose.onNodeWithText("로그인 후 시작할 수 있어요").assertIsDisplayed()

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
        take("home")

        compose.onNodeWithContentDescription("설정").performClick()
        compose.onNodeWithText("개인정보처리방침 (외부 브라우저)")
            .performScrollTo().assertIsDisplayed()
        take("settings")
        compose.onNodeWithText("자막과 화면 테마").performScrollTo().performClick()
        compose.onNodeWithText(appThemeLabel).performScrollTo().assertIsSelected()
        compose.onNodeWithContentDescription("뒤로 가기").performClick()
        compose.onNodeWithContentDescription("뒤로 가기").performClick()

        compose.onNodeWithContentDescription("번역 기록").performClick()
        compose.onNodeWithText("아직 저장된 번역 기록이 없습니다.", substring = true).assertIsDisplayed()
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
        compose.onNodeWithText("분할 화면").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithText("분할 자막 화면 열기").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("분할 자막 화면 열기").performScrollTo().performClick()
        compose.onNodeWithText("영상 옆에, 자막만").assertIsDisplayed()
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
            compose.onNodeWithText("영상 옆에, 자막만").assertIsDisplayed()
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
            compose.onNodeWithText("로그인 후 시작할 수 있어요").assertIsDisplayed()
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

    /**
     * Changing size and density can leave an Android 15 emulator's Pixel Launcher
     * ANR above the app. Compose assertions still pass underneath. Only choose
     * Wait on that exact system dialog, never dismiss an app failure or consent.
     */
    private fun awaitUncoveredWindow() {
        val automation = instrumentation.uiAutomation
        val info = requireNotNull(automation.serviceInfo)
        val originalFlags = info.flags
        info.flags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo = info
        try {
            repeat(10) {
                val roots = automation.windows.mapNotNull { it.root }
                val launcher = roots.firstOrNull { root ->
                    root.packageName?.toString() == "android" &&
                        root.findAccessibilityNodeInfosByText("Pixel Launcher").any { title ->
                            title.text?.toString()?.replace('’', '\'')?.replace(Regex("\\p{Cf}"), "")?.trim()
                                ?.replace(Regex("\\s+"), " ") == "Pixel Launcher isn't responding"
                        }
                }
                if (launcher != null) {
                    val waitAction = launcher.findAccessibilityNodeInfosByText("Wait")
                        .singleOrNull { it.text?.toString() == "Wait" && it.isVisibleToUser }
                    checkNotNull(waitAction) { "Pixel Launcher is covering the app: Wait not found" }
                    check(waitAction.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        "Could not wait for Pixel Launcher"
                    }
                    Thread.sleep(750)
                } else if (automation.rootInActiveWindow?.packageName?.toString() ==
                    instrumentation.targetContext.packageName) {
                    return
                } else {
                    Thread.sleep(250)
                }
            }
            error("A different window is covering the app; refusing to publish a screenshot")
        } finally {
            info.flags = originalFlags
            automation.serviceInfo = info
        }
    }

    // Also catch the observed system dialog if it appeared after the window check.
    // Sample a read-only copy; the evidence is always the original full screenshot.
    private fun verifyNoLauncherDialog(screenshot: Bitmap) {
        val pixels = requireNotNull(screenshot.copy(Bitmap.Config.ARGB_8888, false))
        try {
            var matches = 0
            for (ix in 1 until 24) for (iy in 1 until 32) {
                if (pixels.getPixel(pixels.width * ix / 24, pixels.height * iy / 32) ==
                    0xfff1f0f7.toInt()) matches++
            }
            check(matches < 50) { "Android system dialog obscured capture ($matches of 713 samples)" }
        } finally {
            pixels.recycle()
        }
    }

    private fun capture(folder: File, name: String, variant: Variant) {
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(1_000, 10_000)
        Thread.sleep(350)
        if (Build.VERSION.SDK_INT == 35) awaitUncoveredWindow()
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            assertEquals(variant.width, screenshot.width)
            assertEquals(variant.height, screenshot.height)
            if (Build.VERSION.SDK_INT == 35) verifyNoLauncherDialog(screenshot)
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
