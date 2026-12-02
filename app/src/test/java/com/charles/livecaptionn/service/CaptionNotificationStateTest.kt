package com.charles.livecaptionn.service

import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.speech.RecognitionStatus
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

    @Test fun cloudNotificationShowsMissingPlaybackEvenWhenTheSessionKeepsStreaming() {
        val silent = cloud.copy(status = RecognitionStatus.LISTENING, captureHint = "capturable audio needed")
        assertEquals("OpenAI 연결 유지 · 재생 소리 없음", captionNotificationPresentation(silent).message)
        assertEquals("OpenAI 연결 유지 · 재생 소리 없음", silent.phaseLabel)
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
