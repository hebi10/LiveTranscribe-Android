package com.charles.livecaptionn.ui

import com.charles.livecaptionn.service.PlaybackStage
import com.charles.livecaptionn.service.CaptionRuntimeLine
import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.CaptionDisplayMode
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.speech.RecognitionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitCaptionLayoutTest {
    private val reconnecting = CaptionRuntimeState(
        running = true, status = RecognitionStatus.LISTENING,
        captureHint = "연결 복구 중", translating = true, transcriptLines = listOf(
            CaptionRuntimeLine(1L, "", "이제 산을 넘어갑니다.", isFinal = true),
            CaptionRuntimeLine(2L, "", "미완성 문장")
        )
    )

    @Test fun recoveryKeepsLastFinalInsteadOfDraftEvenInOneLineFocus() {
        val settings = CaptionSettings(readingFocusMode = true)
        val messages = splitCaptionPresentation(reconnecting, settings).messages
        assertEquals(listOf(1L), messages.map { it.id })
        val restored = splitCaptionPresentation(reconnecting.copy(captureHint = null), settings)
        assertEquals(listOf(2L), restored.messages.map { it.id })
    }

    @Test fun splitDistinguishesPreparingReadyAndManualRecovery() {
        val running = CaptionRuntimeState(running = true, status = RecognitionStatus.PROCESSING,
            playbackStage = PlaybackStage.PREPARING)
        fun status(state: CaptionRuntimeState) = splitCaptionPresentation(state, CaptionSettings()).status
        assertTrue(status(running).contains("재생"))
        val live = running.copy(status = RecognitionStatus.LISTENING, playbackStage = PlaybackStage.READY)
        assertTrue(status(live).contains("준비 완료"))
        val delayed = live.copy(captureHint = com.charles.livecaptionn.speech.CAPTION_RESPONSE_WAIT)
        assertTrue(delayed.canReconnect)
        assertEquals("자막 응답 지연", status(delayed))
        assertFalse(delayed.copy(captureHint = "재생 소리 대기 중").canReconnect)
    }

    @Test fun reconnectingIsReportedInsteadOfConcurrentTranslation() {
        val view = splitCaptionPresentation(reconnecting, CaptionSettings())
        assertEquals("다시 연결 중", view.status)
        assertTrue(view.reconnecting)
        assertFalse(view.paused)
    }

    @Test fun sourceOnlyRecoveryKeepsCommittedOriginalsInTheList() {
        val source = reconnecting.copy(captionTask = CaptionTask.TRANSCRIBE, transcriptLines = listOf(
            CaptionRuntimeLine(1L, "First.", isFinal = true),
            CaptionRuntimeLine(2L, "Second.", isFinal = true),
            CaptionRuntimeLine(3L, "Draft")
        ))
        val view = splitCaptionPresentation(source, CaptionSettings(captionDisplayMode = CaptionDisplayMode.CHAT))
        assertEquals(listOf("First.", "Second."), view.messages.map { it.translatedText })
    }

    @Test fun connectedSourceOnlySessionResumesRecognitionWithoutASecondTranslationStatus() {
        val source = reconnecting.copy(captionTask = CaptionTask.TRANSCRIBE, translating = false, captureHint = null)
        val view = splitCaptionPresentation(source, CaptionSettings())
        assertEquals("음성 인식 중", view.status)
        assertFalse(view.reconnecting)
    }

    @Test fun pendingStartDoesNotShowAnOldCaptionAsLiveOrEraseReviewableText() {
        val previous = reconnecting.copy(
            running = false, status = RecognitionStatus.IDLE, captureHint = null, translating = false,
            transcriptLines = reconnecting.transcriptLines.take(1)
        )
        val view = splitCaptionPresentation(previous, CaptionSettings(), startPending = true)
        assertEquals("시작 준비 중", view.status)
        assertEquals(listOf(1L), view.messages.map { it.id })
        assertFalse(view.paused)
    }

    @Test fun silenceShowsItsOwnHintAndNeverOffersResume() {
        val silent = reconnecting.copy(captureHint = "재생 소리 대기 중")
        val view = splitCaptionPresentation(silent, CaptionSettings())
        assertEquals("재생 소리 대기 중", view.status)
        assertFalse(view.reconnecting)
        assertFalse(view.paused)
    }

    @Test fun pauseThenStopOverrideAStaleRecoveryHint() {
        val runtime = reconnecting.copy(paused = true)
        val paused = splitCaptionPresentation(runtime, CaptionSettings())
        assertTrue(paused.paused)
        assertFalse(paused.reconnecting)
        assertEquals("일시정지됨", paused.status)
        val stopping = splitCaptionPresentation(runtime.copy(stopping = true), CaptionSettings())
        assertFalse(stopping.paused)
        assertFalse(stopping.reconnecting)
        assertEquals("종료 중", stopping.status)
    }

    @Test fun aPartialTranslationFailureDoesNotHideResumeWhilePaused() {
        val runtime = reconnecting.copy(paused = true, status = RecognitionStatus.PAUSED, lastError = "일부 번역 실패")
        assertTrue(splitCaptionPresentation(runtime, CaptionSettings()).paused)
        assertEquals("일부 번역 실패", runtime.actionableNotice)
        val failed = runtime.copy(status = RecognitionStatus.ERROR)
        assertFalse(splitCaptionPresentation(failed, CaptionSettings()).paused)
    }

    @Test fun errorDoesNotMasqueradeAsAnAutomaticRecovery() {
        val view = splitCaptionPresentation(reconnecting.copy(lastError = "연결 실패"), CaptionSettings())
        assertEquals("실행 오류", view.status)
        assertFalse(view.reconnecting)
        assertFalse(view.paused)
    }

    @Test fun fullHeightAndWidthShowStatusContext() {
        assertFalse(isSplitCaptionCompact(320f, 300f))
        assertFalse(isSplitCaptionCompact(500f, 700f))
    }

    @Test fun eitherNarrowWidthOrShortHeightUsesCompactHeader() {
        assertTrue(isSplitCaptionCompact(319f, 600f))
        assertTrue(isSplitCaptionCompact(400f, 299f))
        assertTrue(isSplitCaptionCompact(180f, 200f))
    }
}
