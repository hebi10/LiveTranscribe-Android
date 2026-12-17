package com.charles.livecaptionn.service

import com.charles.livecaptionn.speech.SpeechEngine
import org.junit.Assert.*
import org.junit.Test

class CaptionPauseControllerTest {
    @Test fun pauseInvalidatesOutstandingTranslationsButPreservesFinishedCaptions() {
        val complete = CaptionRuntimeLine(1L, "one", "하나", isFinal = true)
        val pending = CaptionRuntimeLine(2L, "two", isFinal = true)
        val draft = CaptionRuntimeLine(3L, "three", "셋")
        val state = CaptionRuntimeState(running = true, originalText = "three", translatedText = "셋",
            suggestedLanguageCode = "ja", transcriptLines = listOf(complete, pending, draft))
        val frozen = retainCompletedCaptions(state)
        assertNull(frozen.suggestedLanguageCode)
        assertEquals(listOf(complete), frozen.transcriptLines)
        assertEquals("하나", frozen.translatedText)
        assertEquals("one", frozen.originalText)
        assertEquals(frozen, applyTranscriptTranslation(frozen, 2L, "둘", true))
        val transcription = state.copy(captionTask = com.charles.livecaptionn.settings.CaptionTask.TRANSCRIBE)
        assertEquals(listOf(complete, pending), retainCompletedCaptions(transcription).transcriptLines)
    }

    @Test fun resumeNeverRevivesWorkFromBeforeThePause() {
        val controller = CaptionPauseController()
        val old = controller.generation
        assertTrue(controller.accepts(old))
        controller.toggle()
        assertFalse(controller.accepts(old))
        assertFalse(controller.accepts(controller.generation))
        controller.toggle()
        assertFalse(controller.accepts(old))
        assertTrue(controller.accepts(controller.generation))
    }

    @Test fun pauseWhilePreparingDefersCaptureUntilResume() {
        val controller = CaptionPauseController()
        val engine = RecordingEngine()

        controller.toggle()
        controller.attach(engine)

        assertTrue(controller.paused)
        assertFalse(controller.hasStarted)
        assertEquals(emptyList<String>(), engine.events)

        controller.toggle()
        assertFalse(controller.paused)
        assertTrue(controller.hasStarted)
        assertEquals(listOf("start"), engine.events)
    }

    @Test fun resumeBeforePreparationCompletesStartsEngineOnceWhenReady() {
        val controller = CaptionPauseController()
        val engine = RecordingEngine()
        controller.toggle()
        controller.toggle()
        assertFalse(controller.hasStarted)

        controller.attach(engine)
        controller.toggle()
        controller.toggle()

        assertEquals(listOf("start", "pause", "resume"), engine.events)
    }

    @Test fun repeatedPreparationPauseRequestsUseTheLatestRequest() {
        val controller = CaptionPauseController()
        val engine = RecordingEngine()
        repeat(3) { controller.toggle() }
        controller.attach(engine)
        assertEquals(emptyList<String>(), engine.events)
        assertTrue(controller.paused)
    }

    private class RecordingEngine : SpeechEngine {
        val events = mutableListOf<String>()
        override fun start() { events += "start" }
        override suspend fun stop() { events += "stop" }
        override fun pause() { events += "pause" }
        override fun resume() { events += "resume" }
    }
}
