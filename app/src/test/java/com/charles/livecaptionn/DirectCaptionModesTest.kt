package com.charles.livecaptionn

import com.charles.livecaptionn.overlay.overlayCaptionMessages
import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.service.applyDirectCaption
import com.charles.livecaptionn.service.completedCaptionSession
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectCaptionModesTest {
    @Test
    fun recognitionDisplaysSourceAndDoesNotInventATranslation() {
        val runtime = CaptionRuntimeState(captionTask = CaptionTask.TRANSCRIBE)
        val result = applyDirectCaption(runtime, 1, "Good morning", true)

        assertEquals("Good morning", overlayCaptionMessages(result).single().translatedText)
        assertEquals("Good morning", result.transcriptLines.single().originalText)
        assertTrue(result.transcriptLines.single().translatedText.isEmpty())
    }

    @Test
    fun onlyActiveOnlineTranslationsFollowTheLiveTail() {
        val active = CaptionRuntimeState(running = true, processingEngine = CaptionProcessingEngine.OPENAI)
        val draft = applyDirectCaption(active, 3, "안녕하세요", false)
        val final = applyDirectCaption(draft, 3, "안녕하세요!", true)
        assertTrue(overlayCaptionMessages(draft).single().liveTranslation)
        assertTrue(overlayCaptionMessages(final).single().liveTranslation)
        // Pausing with a tall final message must not look like a new message at its first line.
        val paused = final.copy(paused = true)
        assertEquals(overlayCaptionMessages(final), overlayCaptionMessages(paused))
        assertEquals(overlayCaptionMessages(paused), overlayCaptionMessages(paused.copy(paused = false)))
        for (state in listOf(final.copy(stopping = true),
            final.copy(running = false), final.copy(processingEngine = CaptionProcessingEngine.OFFLINE))) {
            assertTrue(!overlayCaptionMessages(state).single().liveTranslation)
        }
    }

    @Test
    fun cloudTranslationDisplaysInterimAndKeepsFinalWithoutSource() {
        val runtime = CaptionRuntimeState(processingEngine = CaptionProcessingEngine.OPENAI)
        val draft = applyDirectCaption(runtime, 1, "안녕", false)
        assertEquals("안녕", overlayCaptionMessages(draft).single().translatedText)
        val final = applyDirectCaption(draft, 1, "안녕하세요.", true)
        val completed = completedCaptionSession(
            previousFailure = null,
            terminalFailure = null,
            drained = true,
            sessionPlacement = CaptionPlacement.SPLIT_SCREEN,
            retainedLines = final.transcriptLines,
            processingEngine = CaptionProcessingEngine.OPENAI
        )
        assertEquals("안녕하세요.", overlayCaptionMessages(completed).single().translatedText)
        assertTrue(completed.transcriptLines.single().originalText.isEmpty())
        assertEquals(final, applyDirectCaption(final, 1, "이전 결과", false))
    }
}
