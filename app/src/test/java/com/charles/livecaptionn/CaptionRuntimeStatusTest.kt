package com.charles.livecaptionn

import com.charles.livecaptionn.service.*
import com.charles.livecaptionn.overlay.showsOverlayNotice
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.speech.RecognitionStatus
import org.junit.Assert.*
import org.junit.Test

class CaptionRuntimeStatusTest {
    @Test fun queueTimeAndWorkAreSeparatedOnlyInCompletedSessionDetails() {
        val running = CaptionRuntimeState(running = true)
            .recordRecognitionTiming(1_500, 200)
            .recordTranslationTiming(2_300, 800)
        assertEquals(200L, running.recognitionLatency.lastQueueMs)
        assertEquals(1_500L, running.translationLatency.lastWorkMs)
        assertFalse(running.information!!.contains("대기 200ms"))
        val ended = completedCaptionSession(null, null, true,
            recognitionLatency = running.recognitionLatency, translationLatency = running.translationLatency)
        assertTrue(ended.information!!.contains("인식 대기 200ms · 처리 1300ms"))
        assertTrue(ended.information!!.contains("번역 대기 800ms · 처리 1500ms"))
        assertEquals(0L, CaptionLatencyWindow().record(1, 5).lastWorkMs)
    }

    private val listening = CaptionRuntimeState(running = true, status = RecognitionStatus.LISTENING)

    @Test fun stoppingRetainsSessionAndCaptionUntilCleanupCompletes() {
        val line = CaptionRuntimeLine(1, "hello", "안녕", isFinal = true)
        val ending = stoppingCaptionSession(listening.copy(transcriptLines = listOf(line), paused = true))
        assertTrue(ending.running)
        assertEquals(CaptionPhase.STOPPING, ending.phase)
        val final = applyTranscriptResult(ending, "tail", true, 2)
        val translated = applyTranscriptTranslation(final, 2, "마지막", true)
        assertEquals(CaptionPhase.STOPPING, translated.copy(translating = true, recognizing = true).phase)
        assertEquals(listOf("안녕", "마지막"), translated.transcriptLines.map { it.translatedText })
        val completed = completedCaptionSession(null, null, true)
        assertFalse(completed.stopping)
        assertFalse(completed.running)
    }

    @Test fun earlyStopKeepsStartGateClosedUntilCleanupCompletes() {
        val ending = stoppingCaptionSession(CaptionRuntimeState())
        assertTrue(ending.running)
        assertTrue(ending.stopping)
        assertEquals(CaptionPhase.STOPPING, ending.phase)
        assertFalse(completedCaptionSession(null, null, true).running)
    }

    @Test fun stoppingRetainsErrorAndHidesObsoleteCaptureHintAndLanguageChoice() {
        val ending = stoppingCaptionSession(listening.copy(captureHint = "play audio", suggestedLanguageCode = "ja"), "capture failed")
        assertEquals(CaptionPhase.STOPPING, ending.phase)
        assertEquals("capture failed", ending.actionableNotice)
        assertNull(ending.captureHint)
        assertNull(ending.suggestedLanguageCode)
        assertEquals("capture failed", withRuntimeError(ending, null).lastError)
    }

    @Test fun actualWorkWinsListeningButPauseAndErrorRemainVisible() {
        assertEquals(CaptionPhase.WAITING, listening.phase)
        assertEquals(CaptionPhase.PROCESSING, listening.copy(translating = true).phase)
        assertEquals(CaptionPhase.PROCESSING, listening.copy(recognizing = true).phase)
        assertEquals(CaptionPhase.PAUSED, listening.copy(translating = true, paused = true).phase)
        assertEquals(CaptionPhase.ERROR, listening.copy(translating = true, status = RecognitionStatus.ERROR).phase)
        assertEquals(CaptionPhase.PREPARING, listening.copy(status = RecognitionStatus.IDLE).phase)
    }

    @Test fun displayLabelDistinguishesRecognitionTranslationAndPause() {
        assertEquals("OpenAI 음성 전송 중", listening.phaseLabel)
        assertEquals("음성 인식 중", listening.copy(recognizing = true).phaseLabel)
        assertEquals("한국어로 번역 중", listening.copy(translating = true).phaseLabel)
        assertEquals("음성 인식·번역 중", listening.copy(recognizing = true, translating = true).phaseLabel)
        assertEquals("일시정지", listening.copy(translating = true, paused = true).phaseLabel)
        assertEquals(CaptionPhase.ERROR.label, listening.copy(recognizing = true, lastError = "error").phaseLabel)
    }

    @Test fun failedOrUntranslatedLinesCannotKeepProcessingStatusForever() {
        val pending = applyTranscriptResult(listening, "untranslated", true, 1)
        assertEquals(CaptionPhase.WAITING, pending.phase)
        val failed = pending.copy(translating = false, lastError = "translation failed")
        assertEquals(CaptionPhase.ERROR, failed.phase)
        assertEquals("translation failed", failed.actionableNotice)
    }

    @Test fun collapsedNoticeAppearsOnlyForAnActionableMessage() {
        val settings = CaptionSettings(overlayControlsExpanded = false)
        assertFalse(showsOverlayNotice(buildOverlayUiState(listening, settings)))
        val hint = listening.copy(captureHint = "Unmute and play a supported video app")
        val ui = buildOverlayUiState(hint, settings)
        assertFalse(ui.controlsExpanded)
        assertTrue(showsOverlayNotice(ui))
        assertEquals(hint.captureHint, ui.statusDetail)
        assertFalse(showsOverlayNotice(ui.copy(minimized = true)))
        assertFalse(showsOverlayNotice(buildOverlayUiState(hint.copy(paused = true), settings)))
        val backlog = buildOverlayUiState(listening.copy(skippedSpeechSegments = 2), settings)
        assertFalse(showsOverlayNotice(backlog))
        assertTrue(backlog.information!!.contains("음성 구간 2개"))
        assertEquals("capture failed", buildOverlayUiState(hint.copy(lastError = "capture failed"), settings).statusDetail)
    }

    @Test fun successfulCompletionAndBacklogAreInformationRatherThanErrors() {
        val complete = completedCaptionSession(null, null, true, "language changed", 2, 1)
        assertNull(complete.lastError)
        assertNull(complete.actionableNotice)
        assertEquals(CaptionPhase.IDLE, complete.phase)
        assertTrue(complete.information!!.contains("language changed"))
        assertTrue(complete.information!!.contains("자막 2개"))
        assertEquals(CaptionPhase.ERROR, completedCaptionSession(null, null, false).phase)
    }

    @Test fun recentProcessingTimesAreInformationAndDoNotImplyVideoDelay() {
        assertNull(listening.information)
        val timed = listening.copy(recognitionElapsedMs = 1_250, translationElapsedMs = 2_000)
        assertEquals("최근 처리 시간: 인식 1.3초 · 번역 2.0초", timed.information)
        assertNull(timed.actionableNotice)
        assertEquals(CaptionPhase.WAITING, timed.phase)
        assertEquals("최근 처리 시간: 인식 1.3초 · 번역 2.0초", completedCaptionSession(
            null, null, true, recognitionElapsedMs = 1_250, translationElapsedMs = 2_000).information)
    }
    @Test fun rollingLatencyTracksRecentSamplesWithoutPersistingText() {
        val window = (1L..25L).fold(CaptionLatencyWindow()) { acc, n -> acc.record(n * 100L) }
        assertEquals(20, window.count)
        assertEquals(1_550L, window.averageMs)
        assertEquals(2_500L, window.maximumMs)
        assertEquals(0L, CaptionLatencyWindow().record(-50).maximumMs)
    }

    @Test fun runtimeLatencyIsScopedToSessionAndRetainedOnCompletion() {
        var state = startedCaptionSession()
        repeat(3) { index ->
            state = state.recordRecognitionTiming(1_000L + index * 500L)
            state = state.recordTranslationTiming(2_000L + index * 500L)
        }
        assertTrue(state.information!!.contains("인식 최근 3건 평균 1.5초 · 최대 2.0초"))
        assertTrue(state.information!!.contains("번역 최근 3건 평균 2.5초 · 최대 3.0초"))
        val complete = completedCaptionSession(null, null, true,
            recognitionElapsedMs = state.recognitionElapsedMs,
            translationElapsedMs = state.translationElapsedMs,
            recognitionLatency = state.recognitionLatency,
            translationLatency = state.translationLatency)
        assertTrue(complete.information!!.contains("인식 최근 3건"))
        assertEquals(0, startedCaptionSession(complete).recognitionLatency.count)
        assertEquals(0, startedCaptionSession(complete).translationLatency.count)
    }

}
