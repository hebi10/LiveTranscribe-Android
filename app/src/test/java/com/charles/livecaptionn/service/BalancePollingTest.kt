package com.charles.livecaptionn.service

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BalancePollingTest {
    @Test fun balanceAndAutomaticStopAreSeparateAndOnlyShownForTheActiveAccount() {
        val active = CaptionRuntimeState(running = true, remainingMinutes = 18, balanceSeconds = 2850L)
        assertEquals("잔액 47:30 · 자동 종료 18분", active.meteredTimes)
        assertEquals("잔액 47:30", active.copy(remainingMinutes = null).meteredTimes)
        assertEquals("잔액 180:00", balanceLabel(10800))
        assertEquals("잔액 00:01", balanceLabel(1))
        assertNull(active.copy(running = false).meteredTimes)
        assertNull(active.copy(balanceSeconds = null).meteredTimes)
        assertNull(startedCaptionSession(active).meteredTimes)
    }

    @Test fun eachThresholdIsShownOnceEvenAcrossReconnectAndSkippedPolls() = runTest {
        val remaining = ArrayDeque(listOf(301L, 299L, 299L, 60L, 59L, 0L))
        val alerts = mutableListOf<Int>()
        var active = false
        var stopped: Boolean? = null
        val watch = launch {
            stopped = pollVoiceBalance({ if (active) 1L else null }, { remaining.removeFirst() }, alerts::add)
        }
        testScheduler.advanceTimeBy(18_000)
        assertEquals(6, remaining.size)
        active = true
        testScheduler.advanceTimeBy(11_000)
        assertEquals(listOf(5), alerts)
        active = false
        testScheduler.advanceTimeBy(30_000)
        assertEquals(listOf(5), alerts)
        active = true
        watch.join()
        assertEquals(listOf(5, 1), alerts)
        assertTrue(stopped == true)
        assertTrue(remaining.isEmpty())
    }

    @Test fun reconnectDuringAPollDiscardsItsResultAndChecksTheNewLinkImmediately() = runTest {
        for (stale in listOf(null, 0L, 55L)) {
            var link = 1L
            var requests = 0
            val alerts = mutableListOf<Int>()
            val start = testScheduler.currentTime
            val exhausted = pollVoiceBalance({ link }, {
                requests++
                if (link == 1L) {
                    link = 2L
                    stale
                } else 0L
            }, alerts::add)
            assertTrue(exhausted)
            assertEquals(2, requests)
            assertTrue(alerts.isEmpty())
            assertEquals(start, testScheduler.currentTime)
        }
    }

    @Test fun delayedFailureDuringPauseDoesNotInterruptTheNextConnection() = runTest {
        var active = true
        var requests = 0
        var exhausted: Boolean? = null
        val watch = launch {
            exhausted = pollVoiceBalance({ if (active) 1L else null }, {
                requests++
                if (requests == 1) {
                    active = false
                    null
                } else 0L
            }, {})
        }
        testScheduler.advanceTimeBy(20_000)
        assertNull(exhausted)
        active = true
        watch.join()
        assertTrue(exhausted == true)
        assertEquals(2, requests)
    }

    @Test fun aLowOpeningBalanceWarnsBeforeTheFirstPollAndIsNotRepeated() = runTest {
        var ready = false
        val alerts = mutableListOf<Int>()
        val balances = ArrayDeque(listOf(2L, 0L))
        val watch = launch {
            pollVoiceBalance({ if (ready) 1L else null }, { balances.removeFirst() }, alerts::add, initial = 4L)
        }
        testScheduler.runCurrent()
        assertEquals(listOf(1), alerts)
        assertEquals(2, balances.size)
        ready = true
        watch.join()
        assertEquals(listOf(1), alerts)
    }

    @Test fun aShortInitialBalanceDoesNotAlsoTriggerTheFiveMinuteWarning() = runTest {
        val remaining = ArrayDeque(listOf(59L, 20L, null))
        val alerts = mutableListOf<Int>()
        val exhausted = pollVoiceBalance({ 1L }, { remaining.removeFirst() }, alerts::add)
        assertFalse(exhausted)
        assertEquals(listOf(1), alerts)
    }
}
