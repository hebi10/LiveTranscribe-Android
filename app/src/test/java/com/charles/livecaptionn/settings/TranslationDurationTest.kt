package com.charles.livecaptionn.settings

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TranslationDurationTest {
    @Test fun onlyHalfHourStepsUpToThreeHoursAreValid() {
        assertEquals(listOf(30, 60, 90, 120, 150, 180), TranslationDuration.entries.map { it.minutes })
        for (stored in listOf(null, -1, 0, 29, 45, 181, Int.MAX_VALUE)) {
            assertEquals(30, TranslationDuration.fromMinutes(stored).minutes)
        }
    }

    @Test fun oneDeadlineSpansPeriodicSocketRenewalsAndStopsAtTheSelectedMinute() = runTest {
        for (minutes in listOf(30, 60, 90, 120, 150, 180)) {
            val duration = TranslationDuration.fromMinutes(minutes)
            val start = testScheduler.currentTime
            var stoppedAt: Long? = null
            launch {
                duration.awaitExpiry { testScheduler.currentTime }
                stoppedAt = testScheduler.currentTime
            }
            testScheduler.advanceTimeBy(minutes * 60_000L - 1)
            assertNull(stoppedAt)
            testScheduler.advanceTimeBy(1)
            testScheduler.runCurrent()
            assertEquals(start + minutes * 60_000L, stoppedAt)
        }
    }

    @Test fun stoppingEarlyCancelsTheOldTimer() = runTest {
        val job = launch {
            TranslationDuration.DEFAULT.awaitExpiry { testScheduler.currentTime }
            fail("The timer outlived its session")
        }
        testScheduler.advanceTimeBy(1_000)
        job.cancel()
        testScheduler.advanceUntilIdle()
        assertTrue(job.isCancelled)
    }
}
