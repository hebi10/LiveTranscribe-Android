package com.charles.livecaptionn

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.service.applyDirectCaption
import com.charles.livecaptionn.service.completedCaptionSession
import com.charles.livecaptionn.settings.CaptionPlacement
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Captures the actual idle UI. Never grants transmission consent or opens an audio session. */
@RunWith(AndroidJUnit4::class)
class PlayStoreCaptureTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val captureNames = mutableListOf<String>()

    @Test
    fun captureCurrentAppPreparationAndSettings() {
        val context = instrumentation.targetContext
        assertEquals("Captures must use the separate test package",
            "com.hebi.livetranslate.debug", context.packageName)
        val directory = File(context.getExternalFilesDir(null), "play-captures")
        assertTrue(directory.isDirectory || directory.mkdirs())

        compose.onNodeWithText("바로번역").assertIsDisplayed()
        compose.onNodeWithText("한국어 번역").assertIsSelected()
        compose.onNodeWithText("동영상 음성").assertIsSelected()
        compose.onNodeWithText("팝업").assertIsSelected()
        compose.onNodeWithText("예문 미리 보기").assertIsDisplayed()
        compose.onNodeWithText("자막 시작").assertIsDisplayed()
        compose.onNodeWithText("음성 캡처 권한 허용").assertDoesNotExist()
        capture(directory, "01-home-preparation.png")
        // DataStore commits selections asynchronously, independently of Compose idleness.
        fun select(label: String) {
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                runCatching { compose.onNodeWithText(label).assertIsSelected() }.isSuccess
            }
        }
        select("원문 자막")
        select("마이크")
        compose.onNodeWithText("We're crossing the mountains.").assertIsDisplayed()
        select("한국어 번역")
        select("동영상 음성")
        val relayAvailable = (context.applicationContext as LiveCaptionApp).container.cloudCaptionClient.isAvailable
        fun assertRelayOnly() {
            for (word in listOf("오프라인", "모델 다운로드", "개인 API 키", "Google Play 인증")) {
                compose.onNodeWithText(word, substring = true).assertDoesNotExist()
            }
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
        }
        fun openUnavailablePreview() {
            compose.onNodeWithText("온라인 자막 이용 불가").assertIsDisplayed()
            compose.onNodeWithText("번역 서버 주소가 설정되지 않았습니다.", substring = true).assertExists()
            compose.onNodeWithText("동의하고 시작").assertDoesNotExist()
            compose.onNodeWithText("음성 캡처 권한 허용").assertDoesNotExist()
            assertRelayOnly()
            compose.onNode(hasText("예문 미리 보기") and hasAnyAncestor(isDialog())).performClick()
            compose.onNodeWithText("녹음이나 설정 변경 없이 비교해 보세요.").performScrollTo().assertIsDisplayed()
        }
        fun awaitConsent() {
            compose.waitUntil(timeoutMillis = 15_000) {
                compose.onAllNodesWithText("동의하고 시작").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("동의하고 시작").assertIsDisplayed()
            compose.onNodeWithText("온라인 자막 서비스를 거쳐 OpenAI", substring = true).assertExists()
            assertRelayOnly()
        }

        compose.onNodeWithText("자막 시작").performClick()
        if (relayAvailable) {
            compose.onNodeWithText("시작 준비").assertIsDisplayed()
            compose.onNodeWithText("음성 캡처 권한 허용").assertIsDisplayed()
            compose.onNodeWithText("동영상 음성·마이크 번역에는 Android 마이크 권한이 필요합니다.")
                .performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("2. 다른 앱 위에 자막 표시").assertDoesNotExist()
            compose.onNodeWithText("전체 준비 항목 보기").performScrollTo().performClick()
            compose.onNodeWithText("2. 다른 앱 위에 자막 표시").assertExists()
            compose.onNodeWithText("3. 온라인 자막 연결").assertExists()
            assertRelayOnly()
            compose.onNodeWithText("전체 준비 항목 접기").performScrollTo().performClick()
            compose.onNodeWithText("2. 다른 앱 위에 자막 표시").assertDoesNotExist()
            compose.onNodeWithContentDescription("닫기").performClick()
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
            compose.activityRule.scenario.recreate()
            select("분할")
            compose.onNodeWithText("자막 시작").performClick()
            awaitConsent()
        } else {
            openUnavailablePreview()
        }
        // Keep the approved capture manifest filename. The screen now shows consent or a safe preview.
        capture(directory, "02-model-preparation.png")
        if (relayAvailable) {
            compose.onNodeWithText("취소").performClick()
        } else {
            compose.onNodeWithText("미리 보기 닫기").performScrollTo().performClick()
            select("분할")
        }
        compose.onNodeWithText("분할").assertIsSelected()
        select("원문 자막")
        compose.onNodeWithText("세부 설정").performScrollTo().performClick()
        compose.onNodeWithText("음성 언어").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("자동 감지").assertIsSelected()
        compose.onNodeWithText("일본어").assertIsDisplayed()
        compose.onNodeWithText("영어").assertIsDisplayed()
        assertRelayOnly()
        capture(directory, "03-language-settings.png")
        select("한국어 번역")
        compose.onNodeWithText("한국어로 번역").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("일본어").assertDoesNotExist()
        compose.onNodeWithText("영어").assertDoesNotExist()

        compose.onNodeWithContentDescription("설정").performClick()
        compose.onNodeWithText("개인정보처리방침 (외부 브라우저)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("저장된 번역 기록 관리").assertExists()
        compose.onNodeWithText("이 기기에만 저장").assertDoesNotExist()
        assertRelayOnly()
        capture(directory, "04-privacy-settings.png")

        compose.onNodeWithContentDescription("뒤로 가기").performClick()
        compose.onNodeWithContentDescription("번역 기록").performClick()
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("저장된 기록이 없습니다", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("저장된 기록이 없습니다", substring = true).assertIsDisplayed()
        capture(directory, "05-history-empty.png")

        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("예문 미리 보기").performScrollTo().performClick()
        compose.onNodeWithText("이제 산을 넘어갑니다.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("녹음이나 설정 변경 없이 비교해 보세요.").performScrollTo().assertIsDisplayed()
        for (sample in listOf("팝업", "버블", "분할")) {
            compose.onNodeWithText(sample).performScrollTo().performClick()
            compose.onNodeWithText("이제 산을 넘어갑니다.").performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText("미리 보기 닫기").performScrollTo().performClick()
        compose.onNodeWithText("분할").assertIsSelected()
        compose.onNodeWithText("분할 자막 화면 열기").performScrollTo().performClick()
        compose.onNodeWithText("분할 자막").assertIsDisplayed()
        capture(directory, "06-split-caption-preview.png")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        assertRelayOnly()
        if (relayAvailable) {
            repeat(2) {
                compose.onNodeWithText("자막 시작").assertIsDisplayed().performClick()
                awaitConsent()
                compose.onNodeWithText("취소").performClick()
            }
        } else {
            compose.onNodeWithText("자막 시작").assertIsDisplayed().performClick()
            openUnavailablePreview()
            compose.onNodeWithText("미리 보기 닫기").performScrollTo().performClick()
        }
        compose.activityRule.scenario.onActivity { activity ->
            val store = (activity.application as LiveCaptionApp).container.runtimeStore
            val cloud = CaptionRuntimeState()
            val final = applyDirectCaption(cloud, 41, "마지막 자막 검증", true)
            store.update { completedCaptionSession(null, null, true,
                sessionPlacement = CaptionPlacement.POPUP, retainedLines = final.transcriptLines) }
        }
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithText("마지막 자막 보기").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("마지막 자막 보기").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("마지막 자막").assertIsDisplayed()
        // The caption is a native TextView embedded in Compose. Check rendering separately
        // from accessibility, without assuming the just-dismissed dialog or IME is gone.
        onView(withText("마지막 자막 검증")).check(matches(isDisplayed()))
        assertAccessibleCaption("마지막 자막 검증")
        compose.onNodeWithContentDescription("홈으로").performClick()
        exportBrandGraphics(context, directory)

        val manifest = JSONObject().apply {
            put("sourceRevision", InstrumentationRegistry.getArguments().getString("captureRevision", "local"))
            put("applicationId", context.packageName)
            put("apiLevel", Build.VERSION.SDK_INT)
            put("device", Build.MODEL)
            put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
            put("width", 1080)
            put("height", 1920)
            put("screenshots", JSONArray(captureNames))
            put("graphics", JSONArray().apply {
                put(JSONObject().put("file", "icon.png").put("width", 512).put("height", 512)
                    .put("source", "Existing R.mipmap.ic_launcher background/foreground; no launcher mask"))
                put(JSONObject().put("file", "featureGraphic.png").put("width", 1024).put("height", 500)
                    .put("source", "Existing launcher icon, Android system font, factual Korean app description"))
            })
            put("scope", "Actual MainActivity idle UI including split-caption preview. Models not downloaded; no audio capture or inference exercised; no fabricated transcripts.")
        }
        File(directory, "capture-manifest.json").writeText(manifest.toString(2), Charsets.UTF_8)
        preserveCapturesBeforeTestAppRemoval()
    }

    private fun assertAccessibleCaption(caption: String) {
        val automation = instrumentation.uiAutomation
        val info = requireNotNull(automation.serviceInfo)
        val originalFlags = info.flags
        try {
            info.flags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = info
            val decor = compose.activity.window.decorView
            val windowId = compose.runOnIdle { decor.createAccessibilityNodeInfo().windowId }
            compose.waitUntil(timeoutMillis = 15_000) {
                val root = automation.windows.firstOrNull { it.id == windowId }?.root
                    ?: automation.rootInActiveWindow?.takeIf { it.windowId == windowId }
                root != null && root.packageName == instrumentation.targetContext.packageName &&
                    root.containsVisibleCaption(caption)
            }
        } finally {
            info.flags = originalFlags
            automation.serviceInfo = info
        }
    }

    private fun AccessibilityNodeInfo.containsVisibleCaption(caption: String): Boolean {
        if (isVisibleToUser && text?.toString() == caption) return true
        return (0 until childCount).any { getChild(it)?.containsVisibleCaption(caption) == true }
    }

    private fun capture(directory: File, name: String) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        val frameCommitted = CountDownLatch(1)
        compose.runOnUiThread {
            val view = compose.activity.window.decorView
            view.viewTreeObserver.registerFrameCommitCallback { frameCommitted.countDown() }
            view.postInvalidateOnAnimation()
        }
        assertTrue("The current Android frame must be committed before capture",
            frameCommitted.await(10, TimeUnit.SECONDS))
        instrumentation.uiAutomation.waitForIdle(1_000, 10_000)
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) {
            "Android did not return a device screenshot"
        }
        try {
            assertEquals("Set emulator wm size to 1080x1920", 1080, bitmap.width)
            assertEquals("Set emulator wm size to 1080x1920", 1920, bitmap.height)
            File(directory, name).outputStream().use { output ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
        } finally {
            bitmap.recycle()
        }
        captureNames.lastOrNull()?.let { previous ->
            assertTrue("Different app screens must not repeat the previous device frame",
                !File(directory, name).readBytes().contentEquals(File(directory, previous).readBytes()))
        }
        captureNames += name
    }

    private fun exportBrandGraphics(context: Context, directory: File) {
        val icon = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        try {
            drawLauncherLayers(context, Canvas(icon), 0, 0, 512)
            saveBitmap(icon, File(directory, "icon.png"))

            val feature = Bitmap.createBitmap(1024, 500, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(feature)
                canvas.drawColor(Color.rgb(3, 4, 36))
                drawLauncherLayers(context, canvas, 64, 142, 216)
                val title = "바로번역"
                val description = "영상 소리도, 만화 속 대사도 한국어로"
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    textSize = 56f
                }
                assertTrue(title.filterNot { it.isWhitespace() }.all { paint.hasGlyph(it.toString()) })
                assertTrue(paint.measureText(title) <= 612f)
                canvas.drawText(title, 348f, 225f, paint)
                paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                paint.textSize = 28f
                paint.color = Color.rgb(58, 250, 181)
                assertTrue(description.filterNot { it.isWhitespace() }.all { paint.hasGlyph(it.toString()) })
                assertTrue(paint.measureText(description) <= 612f)
                canvas.drawText(description, 348f, 282f, paint)
                saveBitmap(feature, File(directory, "featureGraphic.png"))
            } finally {
                feature.recycle()
            }
        } finally {
            icon.recycle()
        }
    }

    private fun drawLauncherLayers(context: Context, canvas: Canvas, x: Int, y: Int, size: Int) {
        val launcher = requireNotNull(context.getDrawable(R.mipmap.ic_launcher)).mutate()
        if (launcher is AdaptiveIconDrawable) {
            for (layer in listOf(launcher.background, launcher.foreground)) {
                // The adaptive source already reserves its safe zone. Reproduce Android's bleed.
                val extra = (size * AdaptiveIconDrawable.getExtraInsetFraction()).toInt()
                canvas.save()
                canvas.clipRect(x, y, x + size, y + size)
                layer.setBounds(x - extra, y - extra, x + size + extra, y + size + extra)
                layer.draw(canvas)
                canvas.restore()
            }
        } else {
            launcher.setBounds(x, y, x + size, y + size)
            launcher.draw(canvas)
        }
    }

    private fun saveBitmap(bitmap: Bitmap, file: File) {
        file.outputStream().use { output ->
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
    }

    private fun preserveCapturesBeforeTestAppRemoval() {
        readShellOutput("mkdir -p /sdcard/Download/hebi-play-captures")
        readShellOutput("cp -R /sdcard/Android/data/com.hebi.livetranslate.debug/files/play-captures/. /sdcard/Download/hebi-play-captures/")
        val exported = readShellOutput("ls -1 /sdcard/Download/hebi-play-captures")
            .lineSequence().filter { it.isNotBlank() }.toSet()
        val expected = (captureNames + listOf("icon.png", "featureGraphic.png", "capture-manifest.json")).toSet()
        assertEquals("All device captures must survive Gradle's test app cleanup", expected, exported)
    }

    private fun readShellOutput(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
}
