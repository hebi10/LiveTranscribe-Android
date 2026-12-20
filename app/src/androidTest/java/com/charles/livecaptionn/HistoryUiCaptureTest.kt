package com.charles.livecaptionn

import android.content.ClipDescription
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.data.TranscriptEntry
import com.charles.livecaptionn.data.TranscriptHistoryStore
import com.charles.livecaptionn.ui.HistoryCopyMenu
import com.charles.livecaptionn.ui.HistoryScreen
import com.charles.livecaptionn.ui.historyClipData
import com.charles.livecaptionn.ui.l10n.UiStringsProvider
import com.charles.livecaptionn.ui.theme.CaptionFrameTheme
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Local sample transcript fixture for UI QA, never a generated Play listing or ASR result. */
@RunWith(AndroidJUnit4::class)
class HistoryUiCaptureTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun emptyHistoryShowsLocalPolicyAndOnlyTogglesFutureSaving() {
        val file = File(instrumentation.targetContext.cacheDir, "history-empty-${System.nanoTime()}.json")
        val store = TranscriptHistoryStore(file, forTesting = true)
        val saving = MutableStateFlow(false)
        compose.setContent {
            UiStringsProvider {
                CaptionFrameTheme(darkTheme = true) {
                    HistoryScreen(store, saving, onHistorySavingChange = { saving.value = it }, onBack = {})
                }
            }
        }
        val toggle = compose.onNodeWithText("이 기기에만 저장")
        toggle.assertIsEnabled().assertIsOff().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("최대 500개, 꺼도 기존 기록 유지").performScrollTo().assertIsDisplayed()
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("저장된 기록이 없습니다"))
        compose.onNodeWithText("저장된 기록이 없습니다").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        list.performScrollToNode(hasText("이 기기에만 저장"))
        toggle.performClick().assertIsOn()
        toggle.performClick().assertIsOff()
        assertTrue(runBlocking { store.getAll().isEmpty() })
    }

    @Test fun copyMenuDoesNotExportAnythingUntilAChoiceIsMade() {
        val entry = TranscriptEntry(
            id = "qa-clipboard", originalText = "Sample", translatedText = "예시",
            sourceLanguage = "en", targetLanguage = "ko"
        )
        // Collect the payload in memory without reading or overwriting the device clipboard.
        val copies = mutableListOf<String>()
        compose.setContent {
            CaptionFrameTheme(darkTheme = true) {
                HistoryCopyMenu(entry = entry, onCopy = { copies.add(it) })
            }
        }
        compose.onNodeWithContentDescription("복사").performClick()
        compose.onNodeWithText("원문 복사").assertIsDisplayed()
        compose.runOnIdle { assertTrue(copies.isEmpty()) }
        compose.onNodeWithText("둘 다 복사").performClick()
        compose.runOnIdle {
            assertEquals("예시\nSample", copies.single())
            val clip = historyClipData(copies.single())
            assertEquals("예시\nSample", clip.getItemAt(0).text.toString())
            assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
        }
    }

    @Test fun captureHistoryListSearchDeleteAndDarkTheme() {
        val context = instrumentation.targetContext
        assertEquals("com.hebi.livetranslate.debug", context.packageName)
        val qaFile = File(context.cacheDir, "caption-frame-ui-qa.json")
        qaFile.delete()
        File(context.cacheDir, "caption-frame-ui-qa.json.bak").delete()
        val store = TranscriptHistoryStore(qaFile, forTesting = true)
        runBlocking {
            store.add(TranscriptEntry(
                id = "qa-first", originalText = "This is a sample for interface testing.",
                translatedText = "인터페이스 확인을 위한 예시 번역 A",
                sourceLanguage = "en", targetLanguage = "ko"
            ))
            store.add(TranscriptEntry(
                id = "qa-second", originalText = "Another sample caption for the history list.",
                translatedText = "인터페이스 확인을 위한 예시 번역 B",
                sourceLanguage = "en", targetLanguage = "ko"
            ))
        }
        val output = File(context.getExternalFilesDir(null), "history-qa-captures")
        assertTrue(output.isDirectory || output.mkdirs())
        val darkMode = mutableStateOf(false)
        val saving = MutableStateFlow(true)
        compose.setContent {
            UiStringsProvider {
                CaptionFrameTheme(darkTheme = darkMode.value) {
                    HistoryScreen(
                        historyStore = store,
                        historySavingEnabled = saving,
                        onHistorySavingChange = { saving.value = it },
                        onBack = {}
                    )
                }
            }
        }
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithText("인터페이스 확인을 위한 예시 번역 B")
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("저장된 기록 2개").assertIsDisplayed()
        capture(output, "qa-10-history-list-light.png")

        compose.onNode(hasSetTextAction()).performTextInput("없는검색결과")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.onNodeWithText("검색 결과 0개 / 전체 2개").assertIsDisplayed()
        compose.onNodeWithText("검색 결과가 없습니다.", substring = true).assertIsDisplayed()
        capture(output, "qa-11-history-no-results.png")

        compose.onNodeWithContentDescription("검색어 지우기").performClick()
        compose.onAllNodesWithContentDescription("삭제")[0].performClick()
        compose.onNodeWithText("기록 삭제").assertIsDisplayed()
        capture(output, "qa-12-history-delete-confirm.png")
        compose.onNodeWithText("취소").performClick()

        compose.runOnUiThread { darkMode.value = true }
        compose.waitForIdle()
        capture(output, "qa-13-history-list-dark.png")

        compose.onNodeWithText("이 기기에만 저장").performScrollTo().performClick().assertIsOff()
        compose.onNode(hasSetTextAction()).performTextInput("another")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.onNodeWithText("검색 결과 1개 / 전체 2개").assertIsDisplayed()
        compose.onNode(hasText("전체 삭제") or hasContentDescription("전체 삭제")).performClick()
        compose.onNodeWithText("저장된 번역 기록 2개를 모두 삭제합니다.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("취소").performClick()
        assertEquals(2, runBlocking { store.getAll().size })

        val names = listOf(
            "qa-10-history-list-light.png", "qa-11-history-no-results.png",
            "qa-12-history-delete-confirm.png", "qa-13-history-list-dark.png"
        )
        val manifest = JSONObject().apply {
            put("applicationId", context.packageName)
            put("scope", "Synthetic local history UI QA only; never use as Play Store screenshots.")
            put("screenshots", JSONArray(names))
        }
        File(output, "qa-history-manifest.json").writeText(manifest.toString(2), Charsets.UTF_8)
        readShell("mkdir -p /sdcard/Download/hebi-history-qa-captures")
        readShell(
            "cp -R /sdcard/Android/data/${context.packageName}/files/history-qa-captures/. " +
                "/sdcard/Download/hebi-history-qa-captures/"
        )
        val exported = readShell("ls -1 /sdcard/Download/hebi-history-qa-captures")
            .lineSequence().filter { it.isNotBlank() }.toSet()
        assertTrue(exported.containsAll(names + "qa-history-manifest.json"))
        qaFile.delete()
        File(context.cacheDir, "caption-frame-ui-qa.json.bak").delete()
    }

    private fun readShell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)
        ).bufferedReader().use { it.readText() }

    private fun capture(folder: File, name: String) {
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(1_000, 10_000)
        Thread.sleep(400)
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            assertEquals(1080, screenshot.width)
            assertEquals(1920, screenshot.height)
            File(folder, name).outputStream().use {
                assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            screenshot.recycle()
        }
    }
}
