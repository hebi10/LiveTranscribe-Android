package com.charles.livecaptionn.update

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.charles.livecaptionn.MainActivity
import com.charles.livecaptionn.captureTranslationUi
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayUpdateDialogTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun downloadedPromptIsInADialogAndCanBeDeferred() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preview = Intent(context, MainActivity::class.java)
            .putExtra("play_update_preview", "downloaded")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(preview).use {
            val install = hasTestTag("play-update-install") and hasAnyAncestor(isDialog())
            compose.waitUntil(15_000) { compose.onAllNodes(install).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(install).assertIsDisplayed()
            compose.onNodeWithText("재시작 후 설치").assertIsDisplayed()
            captureTranslationUi("restart")
            compose.onNodeWithText("나중에").performClick()
            compose.onNode(install).assertDoesNotExist()
            compose.onNodeWithText("영상 번역").assertIsDisplayed()
        }
    }
}
