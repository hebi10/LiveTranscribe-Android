package com.charles.livecaptionn.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSignalWatchdogTest {
    @Test fun missingPlaybackIsReportedAgainAfterAudioReturns() {
        val hints = mutableListOf<Boolean>()
        val watchdog = PlaybackSignalWatchdog { hints += it }

        watchdog.observe(hasSignal = false, nowMs = 500)
        watchdog.observe(hasSignal = false, nowMs = 3_499)
        assertEquals(emptyList<Boolean>(), hints)
        watchdog.observe(hasSignal = false, nowMs = 3_500)
        watchdog.observe(hasSignal = false, nowMs = 4_000)
        watchdog.observe(hasSignal = true, nowMs = 4_100)
        assertEquals(listOf(true, false), hints)

        watchdog.observe(hasSignal = false, nowMs = 5_000)
        watchdog.observe(hasSignal = true, nowMs = 7_800)
        watchdog.observe(hasSignal = false, nowMs = 8_000)
        watchdog.observe(hasSignal = false, nowMs = 10_999)
        assertEquals(listOf(true, false), hints)
        watchdog.observe(hasSignal = false, nowMs = 11_000)
        assertEquals(listOf(true, false, true), hints)
    }

    @Test fun playbackPauseClearsHintAndExcludesPausedTime() {
        val hints = mutableListOf<Boolean>()
        val watchdog = PlaybackSignalWatchdog { hints += it }
        watchdog.observe(hasSignal = false, nowMs = 0)
        watchdog.observe(hasSignal = false, nowMs = 3_000)

        watchdog.reset()
        watchdog.observe(hasSignal = false, nowMs = 60_000)
        watchdog.observe(hasSignal = false, nowMs = 62_999)
        assertEquals(listOf(true, false), hints)
        watchdog.observe(hasSignal = false, nowMs = 63_000)
        assertEquals(listOf(true, false, true), hints)
    }
}
