package com.charles.livecaptionn

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.data.CaptionProfile
import com.charles.livecaptionn.data.FileCaptionProfileRepository
import com.charles.livecaptionn.data.FileGlossaryRepository
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.ui.CaptionToolsScreen
import com.charles.livecaptionn.ui.theme.CaptionFrameTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic UI actions against separate, test-only files; never a real translation result. */
@RunWith(AndroidJUnit4::class)
class CaptionToolsUiTest {
    @get:Rule val compose = createComposeRule()

    private fun findInToolList(text: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun waitForSavedItem(text: String) {
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty()
        }
        findInToolList(text)
    }

    @Test fun glossaryAddEditDeletePersistsToLocalRepository() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val path = File(cache, "final-qa-01-glossary-ui.json")
        path.delete()
        val profilesPath = File(cache, "final-qa-01-unused-profiles.json")
        profilesPath.delete()
        val glossary = FileGlossaryRepository(path, forTesting = true)
        val profiles = FileCaptionProfileRepository(profilesPath, forTesting = true)
        compose.setContent {
            CaptionFrameTheme(darkTheme = false) {
                CaptionToolsScreen(glossaryRepository = glossary, profileRepository = profiles,
                    currentSettings = CaptionSettings(), canChangeSettings = true,
                    onApplyProfile = { true }, onBack = {})
            }
        }
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithText("등록한 용어가 없습니다.").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("용어집").assertIsSelected().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("용어 추가").performScrollTo().performClick()
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("API")
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("인터페이스")
        compose.onNodeWithText("인터페이스 사용법을 알아봅니다.").performScrollTo().assertIsDisplayed()
        compose.onAllNodes(hasSetTextAction())[2].performScrollTo().performTextReplacement("api 문서")
        compose.onNodeWithText("인터페이스 문서").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("대소문자 구별").performScrollTo().performClick()
        compose.onNodeWithText("일치하는 표현이 없습니다.").performScrollTo().assertIsDisplayed()
        assertTrue(runBlocking { glossary.list().isEmpty() })
        compose.onNodeWithText("저장").performClick()
        waitForSavedItem("인터페이스")
        assertEquals("인터페이스", runBlocking { glossary.list().single().replacement })

        compose.onNodeWithText("수정").performScrollTo().performClick()
        compose.onAllNodes(hasSetTextAction())[1].performTextReplacement("응용 인터페이스")
        compose.onNodeWithText("응용 인터페이스 사용법을 알아봅니다.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("저장").performClick()
        // A dismissed editor can leave a frame of the previous lazy list behind.
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithText("인터페이스").fetchSemanticsNodes().isEmpty()
        }
        waitForSavedItem("응용 인터페이스")
        assertEquals(1, runBlocking { glossary.list().size })
        assertEquals("응용 인터페이스", runBlocking { glossary.list().single().replacement })

        compose.onNodeWithText("삭제").performScrollTo().performClick()
        compose.onNodeWithText("항목 삭제").assertIsDisplayed()
        val deleteButtons = compose.onAllNodesWithText("삭제")
        deleteButtons[deleteButtons.fetchSemanticsNodes().lastIndex].performClick()
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithText("등록한 용어가 없습니다.").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(runBlocking { glossary.list().isEmpty() })
        path.delete()
        profilesPath.delete()
    }

    @Test fun presetSavesAppliesAndBlocksEditingDuringActiveTranslation() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val glossaryPath = File(cache, "final-qa-01-empty-glossary.json")
        val profilePath = File(cache, "final-qa-01-presets-ui.json")
        glossaryPath.delete()
        profilePath.delete()
        val glossary = FileGlossaryRepository(glossaryPath, forTesting = true)
        val profiles = FileCaptionProfileRepository(profilePath, forTesting = true)
        val editable = mutableStateOf(true)
        val applied = mutableStateOf<CaptionProfile?>(null)
        compose.setContent {
            CaptionFrameTheme(darkTheme = true) {
                CaptionToolsScreen(glossaryRepository = glossary, profileRepository = profiles,
                    currentSettings = CaptionSettings(), canChangeSettings = editable.value,
                    onApplyProfile = { profile ->
                        applied.value = profile
                        true
                    }, onBack = {})
            }
        }
        compose.onNodeWithText("프리셋").assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
        compose.onNodeWithText("용어 추가").assertDoesNotExist()
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithText("저장된 자막 프리셋이 없습니다.").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("현재 설정으로 프리셋 추가").performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextInput("영화 자막")
        compose.onNodeWithText("일본어").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("원문 함께 표시").assertDoesNotExist()
        compose.onNodeWithText("저장").performClick()
        waitForSavedItem("영화 자막")
        assertEquals("ja", runBlocking { profiles.list().single().sourceLanguage })
        findInToolList("용어집")
        compose.onNodeWithText("용어집").performClick()
        compose.onNodeWithText("영화 자막").assertDoesNotExist()
        compose.onNodeWithText("프리셋").performClick()
        findInToolList("영화 자막")
        compose.onNodeWithText("미리 보기").performScrollTo().performClick()
        compose.onNodeWithText("현재 설정").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("적용 후").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("일본어", substring = true) and hasAnyAncestor(isDialog()))
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("취소").performClick()
        assertNull(applied.value)
        compose.onNodeWithText("미리 보기").performScrollTo().performClick()
        compose.onNodeWithText("적용").performClick()
        compose.waitUntil(timeoutMillis = 15_000) { applied.value != null }
        assertEquals("ja", applied.value?.sourceLanguage)
        compose.runOnUiThread { editable.value = false }
        compose.onNodeWithText("미리 보기").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("수정").performScrollTo().assertIsNotEnabled()
        glossaryPath.delete()
        profilePath.delete()
    }
}
