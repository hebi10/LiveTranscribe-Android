package com.charles.livecaptionn

import com.charles.livecaptionn.service.CaptionPauseController
import com.charles.livecaptionn.service.CaptionTranslationQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CaptionTranslationQueueTest {
    @Test fun pauseReleasesTheWorkerWithoutLosingTheFirstResumedCaption() = runTest {
        val pause = CaptionPauseController()
        val translated = mutableListOf<String>()
        var cancelled = false
        val queue = CaptionTranslationQueue<Pair<Long, String>>(this) { (generation, text) ->
            pause.translateIfCurrent(generation) {
                if (text == "old") {
                    try { delay(15_000) } finally { cancelled = true }
                }
                text
            }?.let { translated += it }
        }
        queue.submitFinal(pause.generation to "old")
        runCurrent()
        queue.submitFinal(pause.generation to "stale")
        pause.toggle()
        pause.toggle()
        for (value in listOf("one", "two", "three")) {
            queue.submitFinal(pause.generation to value)
            runCurrent()
        }
        assertTrue(cancelled)
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(listOf("one", "two", "three"), translated)
        assertTrue(queue.finish())
    }

    @Test fun normalTranslationFailureStillReachesTheCaller() = runTest {
        val pause = CaptionPauseController()
        val failure = runCatching {
            pause.translateIfCurrent(pause.generation) { error("model") }
        }.exceptionOrNull()
        assertEquals("model", failure?.message)
        assertEquals("next", pause.translateIfCurrent(pause.generation) { "next" })
    }

    @Test fun defaultDrainAllowsActiveAndTwoRetainedNativeDeadlines() = runTest {
        val translated = mutableListOf<String>()
        val queue = CaptionTranslationQueue<String>(this) {
            delay(15_000)
            translated += it
        }
        queue.submitFinal("active")
        runCurrent()
        assertEquals(0, queue.pendingFinalCount)
        queue.submitFinal("pending one")
        assertEquals(1, queue.pendingFinalCount)
        queue.submitFinal("pending two")
        assertEquals(2, queue.pendingFinalCount)

        assertTrue(queue.finish())
        assertEquals(0, queue.pendingFinalCount)
        assertEquals(listOf("active", "pending one", "pending two"), translated)
    }

    @Test fun slowWorkerKeepsOnlyLatestTwoPendingFinals() = runTest {
        val translated = mutableListOf<String>()
        val queue = CaptionTranslationQueue<String>(this, nowMs = { testScheduler.currentTime }) {
            delay(100)
            translated += it
        }
        assertTrue(queue.submitFinal("running"))
        runCurrent()
        repeat(8) { assertTrue(queue.submitFinal("pending ${it + 1}")) }

        assertTrue(queue.finish())
        assertEquals(listOf("running", "pending 7", "pending 8"), translated)
    }

    @Test fun liveWorkerCatchesUpOnlyWhenFreshSpeechSupersedesAStaleBacklog() = runTest {
        val outputs = mutableListOf<String>()
        val dropped = mutableListOf<String>()
        val queue = CaptionTranslationQueue<String>(this, nowMs = { testScheduler.currentTime },
            isCaptureLive = { true }, onFinalDropped = dropped::add) {
            if (it == "active") delay(6_000)
            outputs += it
        }
        queue.submitFinal("active")
        runCurrent()
        queue.submitFinal("stale")
        advanceTimeBy(5_500)
        queue.submitFinal("latest")
        advanceTimeBy(501)
        assertTrue(queue.finish())
        assertEquals(listOf("active", "latest"), outputs)
        assertEquals(listOf("stale"), dropped)
    }

    @Test fun stopStillAcceptsRecognitionTailWithoutSkippingAnOlderFinal() = runTest {
        val outputs = mutableListOf<String>()
        val dropped = mutableListOf<String>()
        var capturing = true
        val queue = CaptionTranslationQueue<String>(this, nowMs = { testScheduler.currentTime },
            isCaptureLive = { capturing }, onFinalDropped = dropped::add) {
            if (it == "active") delay(6_000)
            outputs += it
        }
        queue.submitFinal("active")
        runCurrent()
        queue.submitFinal("waiting")
        advanceTimeBy(5_500)
        capturing = false
        assertTrue(queue.submitFinal("recognition tail"))
        advanceTimeBy(501)
        assertTrue(queue.finish())
        assertEquals(listOf("active", "waiting", "recognition tail"), outputs)
        assertTrue(dropped.isEmpty())
    }

    @Test fun keepEveryFinalWhenThePairIsCloseOrThereIsNoNewSpeech() = runTest {
        for (secondAt in listOf(400L, 4_900L)) {
            val outputs = mutableListOf<String>()
            val queue = CaptionTranslationQueue<String>(this, nowMs = { testScheduler.currentTime },
                isCaptureLive = { true }) {
                if (it == "active") delay(if (secondAt == 400L) 8_000 else 4_999)
                outputs += it
            }
            queue.submitFinal("active")
            runCurrent()
            queue.submitFinal("first")
            advanceTimeBy(secondAt)
            queue.submitFinal("second")
            advanceTimeBy(8_001)
            assertTrue(queue.finish())
            assertEquals(listOf("active", "first", "second"), outputs)
        }
    }

    @Test fun overflowReportsEachOldestPendingFinalOutsideQueueLock() = runTest {
        val translated = mutableListOf<String>()
        val dropped = mutableListOf<String>()
        lateinit var queue: CaptionTranslationQueue<String>
        queue = CaptionTranslationQueue(
            this,
            nowMs = { testScheduler.currentTime },
            maxPendingFinals = 2,
            onFinalDropped = {
                val lock = queue.javaClass.getDeclaredField("lock").apply { isAccessible = true }.get(queue)
                assertFalse("Eviction callback must not hold the queue lock", Thread.holdsLock(lock))
                dropped += it
            }
        ) {
            delay(100)
            translated += it
        }
        assertTrue(queue.submitFinal("running"))
        runCurrent()
        queue.submitPartial("superseded partial")
        repeat(8) { assertTrue(queue.submitFinal("pending ${it + 1}")) }

        assertEquals((1..6).map { "pending $it" }, dropped)
        assertTrue(queue.finish())
        assertEquals(listOf("running", "pending 7", "pending 8"), translated)
    }

    @Test fun configuredCapacityCanKeepOnePendingFinal() = runTest {
        val translated = mutableListOf<String>()
        val queue = CaptionTranslationQueue<String>(this, maxPendingFinals = 1) {
            delay(100)
            translated += it
        }
        queue.submitFinal("running")
        runCurrent()
        queue.submitFinal("old")
        queue.submitFinal("new")

        assertTrue(queue.finish())
        assertEquals(listOf("running", "new"), translated)
    }

    @Test fun pendingFinalCapacityMustBePositive() = runTest {
        for (capacity in listOf(0, -1)) {
            assertThrows(IllegalArgumentException::class.java) {
                CaptionTranslationQueue<String>(this, maxPendingFinals = capacity) {}
            }
        }
    }

    @Test fun cancelledQueueCannotReportSuccessfulDrain() = runTest {
        val queue = CaptionTranslationQueue<String>(this) { delay(100) }
        queue.submitFinal("active")
        runCurrent()
        queue.cancel()
        assertFalse(queue.finish())
        assertNoBufferedWork(queue)
    }

    @Test fun finishRejectsNewWorkWhileDrainingRetainedFinals() = runTest {
        val translated = mutableListOf<String>()
        val queue = CaptionTranslationQueue<String>(this, nowMs = { testScheduler.currentTime }) {
            delay(100)
            translated += it
        }
        queue.submitFinal("running")
        runCurrent()
        queue.submitFinal("retained")
        val finishing = async { queue.finish() }
        runCurrent()

        assertFalse(queue.submitFinal("late final"))
        assertFalse(queue.submitPartial("late partial"))
        assertTrue(finishing.await())
        assertEquals(listOf("running", "retained"), translated)
        assertNoBufferedWork(queue)
    }

    @Test fun cancellingWorkerScopeDoesNotStartPendingTranslations() = runTest {
        val workerJob = Job(coroutineContext[Job])
        val scope = CoroutineScope(coroutineContext + workerJob)
        val started = mutableListOf<String>()
        val queue = CaptionTranslationQueue<String>(scope, nowMs = { testScheduler.currentTime }) {
            started += it
            if (it == "running") {
                try {
                    delay(10_000)
                } catch (_: CancellationException) {
                    // A translator may swallow cancellation; the queue must still stop.
                }
            }
        }
        queue.submitFinal("running")
        runCurrent()
        queue.submitFinal("pending one")
        queue.submitFinal("pending two")
        queue.submitPartial("pending partial")

        workerJob.cancel()
        runCurrent()

        assertEquals(listOf("running"), started)
        assertNoBufferedWork(queue)
        assertFalse(queue.submitFinal("after cancellation"))
        assertFalse(queue.submitPartial("after cancellation"))
    }

    @Test fun cancellationBeforeWorkerStartsReleasesBufferedWork() = runTest {
        val workerJob = Job(coroutineContext[Job])
        val scope = CoroutineScope(coroutineContext + workerJob)
        val translated = mutableListOf<String>()
        val queue = CaptionTranslationQueue<String>(scope) { translated += it }
        queue.submitFinal("pending final")
        queue.submitPartial("pending partial")

        workerJob.cancel()
        runCurrent()

        assertTrue(translated.isEmpty())
        assertNoBufferedWork(queue)
        assertFalse(queue.submitFinal("after cancellation"))
    }

    @Test fun cancelImmediatelyReleasesBufferedWorkAndRejectsNewWork() = runTest {
        val started = mutableListOf<String>()
        val queue = CaptionTranslationQueue<String>(this) {
            started += it
            delay(10_000)
        }
        queue.submitFinal("running")
        runCurrent()
        queue.submitFinal("pending final")
        queue.submitPartial("pending partial")

        queue.cancel()
        assertNoBufferedWork(queue)
        runCurrent()

        assertEquals(listOf("running"), started)
        assertFalse(queue.submitFinal("after cancellation"))
        assertFalse(queue.submitPartial("after cancellation"))
    }

    @Test fun cancellingIdleWorkerDoesNotFailItsScope() = runTest {
        val scope = CoroutineScope(coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val queue = CaptionTranslationQueue<String>(scope) {}

        queue.cancel()
        runCurrent()

        assertFalse(queue.submitFinal("after cancellation"))
        assertNoBufferedWork(queue)
    }

    @Test fun finalsDoNotWaitForContinuousPartials() = runTest {
        val translated = mutableListOf<String>()
        val queue = CaptionTranslationQueue<String>(this, nowMs = { testScheduler.currentTime }) { translated += it }
        queue.submitPartial("first partial")
        runCurrent()
        advanceTimeBy(100)
        queue.submitPartial("updated partial")
        queue.submitFinal("confirmed sentence")
        runCurrent()
        assertEquals(listOf("confirmed sentence"), translated)
        assertTrue(queue.finish())
    }

    @Test fun partialsAreCoalescedOnFixedInterval() = runTest {
        val translated = mutableListOf<String>()
        val queue = CaptionTranslationQueue<String>(this, nowMs = { testScheduler.currentTime }) { translated += it }
        queue.submitPartial("one")
        runCurrent()
        advanceTimeBy(100)
        queue.submitPartial("two")
        runCurrent()
        advanceTimeBy(100)
        queue.submitPartial("three")
        runCurrent()
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("three"), translated)
        assertTrue(queue.finish())
    }

    @Test fun finishWaitsForAcceptedFinalsInOrder() = runTest {
        val translated = mutableListOf<String>()
        val queue = CaptionTranslationQueue<String>(this, nowMs = { testScheduler.currentTime }) {
            delay(100)
            translated += it
        }
        queue.submitFinal("one")
        queue.submitFinal("two")
        assertTrue(queue.finish())
        assertEquals(listOf("one", "two"), translated)
        assertFalse(queue.submitFinal("after stop"))
    }

    @Test fun timedOutDrainCancelsWork() = runTest {
        val translated = mutableListOf<String>()
        val queue = CaptionTranslationQueue<String>(this, nowMs = { testScheduler.currentTime }) {
            delay(10_000)
            translated += it
        }
        queue.submitFinal("slow")
        runCurrent()
        queue.submitFinal("buffered one")
        queue.submitFinal("buffered two")
        queue.submitPartial("buffered partial")
        assertFalse(queue.finish(timeoutMillis = 500))
        assertTrue(translated.isEmpty())
        assertNoBufferedWork(queue)
        assertFalse(queue.submitFinal("after timeout"))
        assertFalse(queue.submitPartial("after timeout"))
    }

    private fun assertNoBufferedWork(queue: CaptionTranslationQueue<*>) {
        val finals = queue.javaClass.getDeclaredField("finals").apply { isAccessible = true }.get(queue) as Collection<*>
        val partial = queue.javaClass.getDeclaredField("partial").apply { isAccessible = true }.get(queue)
        assertTrue("Stopped queues must release buffered final references", finals.isEmpty())
        assertNull("Stopped queues must release buffered partial references", partial)
    }
}
