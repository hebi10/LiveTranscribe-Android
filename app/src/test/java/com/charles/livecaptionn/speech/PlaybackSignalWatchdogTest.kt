package com.charles.livecaptionn.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSignalWatchdogTest {
    @Test fun missingPlaybackIsReportedAgainAfterAudioReturns() {
        val hints = mutableListOf<String?>()
        val watchdog = PlaybackSignalWatchdog { hints += it }

        watchdog.observe(hasSignal = false, nowMs = 500)
        watchdog.observe(hasSignal = false, nowMs = 3_499)
        assertEquals(emptyList<String?>(), hints)
        watchdog.observe(hasSignal = false, nowMs = 3_500)
        watchdog.observe(hasSignal = false, nowMs = 4_000)
        watchdog.observe(hasSignal = true, nowMs = 4_100)
        assertEquals(listOf("음성 인식이 되지 않습니다", null), hints)

        watchdog.observe(hasSignal = false, nowMs = 5_000)
        watchdog.observe(hasSignal = true, nowMs = 7_800)
        watchdog.observe(hasSignal = false, nowMs = 8_000)
        watchdog.observe(hasSignal = false, nowMs = 10_999)
        assertEquals(listOf("음성 인식이 되지 않습니다", null), hints)
        watchdog.observe(hasSignal = false, nowMs = 11_000)
        assertEquals(listOf("음성 인식이 되지 않습니다", null, "음성 인식이 되지 않습니다"), hints)
    }

    @Test fun playbackPauseClearsHintAndExcludesPausedTime() {
        val hints = mutableListOf<String?>()
        val watchdog = PlaybackSignalWatchdog { hints += it }
        watchdog.observe(hasSignal = false, nowMs = 0)
        watchdog.observe(hasSignal = false, nowMs = 3_000)

        watchdog.reset()
        watchdog.observe(hasSignal = false, nowMs = 60_000)
        watchdog.observe(hasSignal = false, nowMs = 62_999)
        assertEquals(listOf("음성 인식이 되지 않습니다", null), hints)
        watchdog.observe(hasSignal = false, nowMs = 63_000)
        assertEquals(listOf("음성 인식이 되지 않습니다", null, "음성 인식이 되지 않습니다"), hints)
    }

    @Test fun missingPlaybackAndRecoveryCannotReplaceACaptureFailure() {
        val hints = mutableListOf<String?>()
        var error: String? = null
        val signals = CaptureSignalState({ error = it }, {}, hints::add)
        val watchdog = PlaybackSignalWatchdog(signals::hint)
        watchdog.observe(hasSignal = false, nowMs = 0)
        signals.fail("권한이 없습니다")
        watchdog.observe(hasSignal = false, nowMs = 3_000)
        watchdog.observe(hasSignal = true, nowMs = 3_100)
        assertEquals(emptyList<String?>(), hints)
        assertEquals("권한이 없습니다", error)
    }
}
