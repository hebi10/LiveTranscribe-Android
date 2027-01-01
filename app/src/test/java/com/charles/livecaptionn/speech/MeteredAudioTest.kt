package com.charles.livecaptionn.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class MeteredAudioTest {
    @Test fun startSilenceIsHeldThenTenUninterruptedSecondsPauseCapture() {
        val gate = MeteredAudio()
        val frame = byteArrayOf(0, 0, 1, 0)
        assertEquals(AudioDecision.HOLD, gate.read(frame, 2, 10L))
        assertEquals(AudioDecision.HOLD, gate.read(frame, 2, 10_009L))
        assertEquals(AudioDecision.PAUSE, gate.read(frame, 2, 10_010L))
        gate.reset()
        assertEquals(AudioDecision.SEND, gate.read(frame, 4, 10_100L))
        assertEquals(AudioDecision.SEND, gate.read(frame, 2, 11_000L))
        assertEquals(AudioDecision.SEND, gate.read(frame, 4, 20_999L))
        assertEquals(AudioDecision.SEND, gate.read(frame, 2, 21_000L))
        assertEquals(AudioDecision.PAUSE, gate.read(frame, 2, 31_000L))
    }

    @Test fun reconnectDropsTheOldSilenceAndCannotCountTheOfflineInterval() {
        val gate = MeteredAudio()
        assertEquals(AudioDecision.SEND, gate.read(byteArrayOf(1, 0), 2, 10L))
        assertEquals(AudioDecision.SEND, gate.read(ByteArray(2), 2, 20L))
        gate.reset()
        assertEquals(AudioDecision.HOLD, gate.read(ByteArray(2), 2, 60_000L))
        assertEquals(AudioDecision.HOLD, gate.read(ByteArray(2), 0, 69_999L))
        assertEquals(AudioDecision.PAUSE, gate.read(ByteArray(2), 0, 70_000L))
    }
}
