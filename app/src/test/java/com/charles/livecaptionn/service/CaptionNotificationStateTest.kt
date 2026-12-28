package com.charles.livecaptionn.service

import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.speech.RecognitionStatus
import com.charles.livecaptionn.speech.CAPTION_RESPONSE_WAIT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptionNotificationStateTest {
    private val cloud = CaptionRuntimeState(
        running = true,
        processingEngine = CaptionProcessingEngine.OPENAI,
        captionTask = CaptionTask.TRANSCRIBE,
        status = RecognitionStatus.PROCESSING,
    )

    @Test fun cloudNotificationDistinguishesConnectingAndListening() {
        val connecting = captionNotificationPresentation(cloud)
        assertEquals("OpenAI 연결 중 · 음성 인식", connecting.message)
        assertEquals(CaptionNotificationPauseAction.PAUSE, connecting.pauseAction)

        val sending = captionNotificationPresentation(cloud.copy(status = RecognitionStatus.LISTENING))
        assertEquals("OpenAI 음성 인식 · 음성 전송 중", sending.message)
    }

    @Test fun onlyAnActiveStalledOnlineSessionOffersManualReconnect() {
        val delayed = cloud.copy(status = RecognitionStatus.LISTENING, captureHint = CAPTION_RESPONSE_WAIT)
        assertEquals(true, captionNotificationPresentation(delayed).canReconnect)
        for (other in listOf(delayed.copy(paused = true), delayed.copy(stopping = true),
            delayed.copy(running = false), delayed.copy(lastError = "오류"), delayed.copy(captureHint = null),
            delayed.copy(status = RecognitionStatus.PROCESSING),
            delayed.copy(processingEngine = CaptionProcessingEngine.OFFLINE))) {
            assertEquals(false, captionNotificationPresentation(other).canReconnect)
        }
    }

    @Test fun cloudNotificationShowsMissingPlaybackEvenWhenTheSessionKeepsStreaming() {
        for (hint in listOf("재생 소리 대기 중", "연결 복구 중")) {
            for (state in listOf(cloud, cloud.copy(status = RecognitionStatus.LISTENING),
                cloud.copy(processingEngine = CaptionProcessingEngine.OFFLINE))) {
                val silent = state.copy(captureHint = hint)
                assertEquals(hint, captionNotificationPresentation(silent).message)
                assertEquals(hint, silent.phaseLabel)
                assertEquals(hint, silent.actionableNotice)
                assertEquals("종료 오류", captionNotificationPresentation(silent.copy(lastError = "종료 오류")).message)
                assertEquals(CaptionNotificationPauseAction.RESUME,
                    captionNotificationPresentation(silent.copy(paused = true)).pauseAction)
            }
        }
    }

    @Test fun pausedSessionOffersResumeAndReportsThatCloudAudioStopped() {
        val notification = captionNotificationPresentation(
            cloud.copy(paused = true, status = RecognitionStatus.LISTENING)
        )
        assertEquals("일시정지 · OpenAI 음성 전송 중지", notification.message)
        assertEquals(CaptionNotificationPauseAction.RESUME, notification.pauseAction)
    }

    @Test fun drainingSessionOffersNoPauseOrResume() {
        val notification = captionNotificationPresentation(cloud.copy(paused = true, stopping = true))
        assertEquals("마지막 자막 처리 중", notification.message)
        assertNull(notification.pauseAction)
    }
}
