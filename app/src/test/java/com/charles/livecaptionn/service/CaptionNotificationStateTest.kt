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
        for (hint in listOf("음성 인식이 되지 않습니다", "연결 복구 중")) {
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
