package com.charles.livecaptionn.service

import com.charles.livecaptionn.overlay.bubbleStatusLabel
import com.charles.livecaptionn.overlay.overlayNoticeText
import com.charles.livecaptionn.overlay.overlayStatusLabel
import com.charles.livecaptionn.overlay.showsOverlayNotice
import com.charles.livecaptionn.settings.CaptionSettings
import org.junit.Assert.*
import org.junit.Test

class BalancePresentationTest {
    private val store = CaptionRuntimeStore().apply { update { startedCaptionSession(it) } }

    private fun report(seconds: Long): CaptionRuntimeState {
        store.update { it.copy(remainingSeconds = seconds) }
        return store.state.value
    }

    @Test fun alertsSurviveSkippedSecondsAndDoNotRepeatAfterResume() {
        assertNull(store.state.value.remainingClock)
        assertNull(report(301).timeWarning)
        assertEquals("이용 시간 5분 이하", report(298).timeWarning)
        assertNull(report(290).timeWarning)
        assertNull(report(301).timeWarning)
        assertNull(report(300).timeWarning)
        val critical = report(59)
        assertEquals("이용 시간 1분 이하", critical.timeWarning)
        assertTrue(captionNotificationPresentation(critical).message.contains("1분 이하"))
        store.update { it.copy(paused = true) }
        store.update { it.copy(paused = false) }
        assertNull(report(58).timeWarning)
        assertNull(report(0).timeWarning)
        store.update { startedCaptionSession(it) }
        assertEquals("이용 시간 1분 이하", report(58).timeWarning)
    }

    @Test fun balanceIsNotInsertedIntoTheCaptionOrHistory() {
        val session = report(300)
        val ui = buildOverlayUiState(session, CaptionSettings())
        assertEquals("5:00", ui.remainingClock)
        assertEquals("이용 시간 5분 이하", ui.timeWarning)
        assertTrue(overlayStatusLabel(ui).contains("5:00"))
        assertTrue(bubbleStatusLabel(ui).contains("5:00"))
        assertTrue(showsOverlayNotice(ui))
        assertFalse(showsOverlayNotice(ui.copy(minimized = true)))
        assertEquals("이용 시간 5분 이하\n재생 소리 없음",
            overlayNoticeText(ui.copy(statusDetail = "재생 소리 없음")))
        assertTrue(bubbleStatusLabel(ui).contains("이용 시간 5분 이하"))
        assertTrue(ui.messages.isEmpty())
        assertTrue(ui.transcriptText.isEmpty())
        assertNull(session.copy(stopping = true).remainingClock)
        assertNull(session.copy(running = false).timeWarning)
        assertEquals("120:30", report(7230).remainingClock)
    }
}
