package com.charles.livecaptionn.speech

import java.util.ArrayDeque
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CaptureAudioBoundaryTest {
    @Test fun resumingDuringStartupDoesNotClaimToBeListeningBeforeRecorderIsReady() {
        var status = RecognitionStatus.IDLE
        val signals = CaptureSignalState({}, { status = it })
        signals.begin()
        signals.pause()
        signals.resume()
        assertEquals(RecognitionStatus.PROCESSING, status)
        signals.ready()
        assertEquals(RecognitionStatus.LISTENING, status)
        signals.pause()
        signals.resume()
        assertEquals(RecognitionStatus.LISTENING, status)
    }

    @Test fun acceptedFrameCannotPublishWhenAPauseRacesWithRecognition() {
        val signals = CaptureSignalState({}, {})
        val boundary = CaptureAudioBoundary(signals) {}
        assertTrue(boundary.prepareRead { true })
        assertTrue(boundary.acceptRead())
        val old = boundary.generation
        var messages = 0
        signals.publishIfCurrent(old) { messages++ }
        signals.pause()
        signals.publishIfCurrent(old) { messages++ }
        signals.resume()
        signals.publishIfCurrent(old) { messages++ }
        assertTrue(boundary.prepareRead { true })
        assertTrue(boundary.acceptRead())
        signals.publishIfCurrent(boundary.generation) { messages++ }
        assertEquals(2, messages)
    }

    @Test fun typedCaptureHintNeverClearsOrReplacesFatalError() {
        var error: String? = null
        var hint: String? = null
        val signals = CaptureSignalState({ error = it }, {}, { hint = it })
        signals.hint("play supported audio")
        assertNull(error)
        assertEquals("play supported audio", hint)
        signals.hint(null)
        assertNull(hint)
        signals.fail("capture failed")
        signals.hint("late hint")
        signals.hint(null)
        signals.ready()
        assertEquals("capture failed", error)
        assertNull(hint)
    }

    @Test fun cloudReadinessAndResumeWaitForAcceptedPcmBeforeListening() {
        var status = RecognitionStatus.IDLE
        val signals = CaptureSignalState({}, { status = it })
        signals.connecting()
        assertEquals(RecognitionStatus.PROCESSING, status)
        signals.ready(listening = false)
        assertEquals(RecognitionStatus.PROCESSING, status)
        signals.listening()
        assertEquals(RecognitionStatus.LISTENING, status)
        signals.pause()
        signals.connecting()
        assertEquals(RecognitionStatus.PAUSED, status)
        signals.resume(listening = false)
        assertEquals(RecognitionStatus.PROCESSING, status)
        signals.listening()
        assertEquals(RecognitionStatus.LISTENING, status)
    }

    @Test fun pauseAndResumeAfterRecorderStartStillDrainBeforeTheFirstRead() {
        val signals = CaptureSignalState({}, {})
        val resumeGenerationAtStart = signals.resumeGeneration
        signals.pause()
        signals.resume()
        // The capture loop is only initialized after AudioRecord.startRecording.
        val boundary = CaptureAudioBoundary(signals, resumeGenerationAtStart) {}
        var drained = false
        assertTrue(boundary.prepareRead { drained = true; true })
        assertTrue(drained)
    }

    @Test fun pauseAndResumeDrainUnreadAudioBeforeAnyLanguageCanAcceptNewPcm() {
        val signals = CaptureSignalState({}, {})
        var utteranceBoundaries = 0
        val boundary = CaptureAudioBoundary(signals) { utteranceBoundaries++ }
        val unread = ArrayDeque<Int>()
        val discarded = mutableListOf<Int>()
        val drain = { while (unread.isNotEmpty()) discarded += unread.removeFirst(); true }
        signals.pause()
        unread += 1
        assertFalse(boundary.prepareRead(drain))
        // More audio arrives during the capture loop's paused delay.
        unread += 2
        signals.resume()
        assertTrue(boundary.prepareRead(drain))
        assertTrue(boundary.acceptRead())
        assertEquals(listOf(1, 2), discarded)
        assertEquals(1, utteranceBoundaries)
    }

    @Test fun pauseAndResumeDuringBlockingReadRejectsPcmAndSeparatesUtterances() {
        val signals = CaptureSignalState({}, {})
        var utteranceBoundaries = 0
        val boundary = CaptureAudioBoundary(signals) { utteranceBoundaries++ }
        assertTrue(boundary.prepareRead { error("No stale PCM before pause") })
        signals.pause()
        signals.resume()
        assertFalse(boundary.acceptRead())
        assertEquals(1, utteranceBoundaries)
        var drained = false
        assertTrue(boundary.prepareRead { drained = true; true })
        assertTrue(drained)
        assertTrue(boundary.acceptRead())
        assertEquals(1, utteranceBoundaries)
    }

    @Test fun incompleteResumeDrainCannotFeedStaleAudio() {
        val signals = CaptureSignalState({}, {})
        val boundary = CaptureAudioBoundary(signals) {}
        signals.pause()
        signals.resume()
        assertFalse(boundary.prepareRead { false })
        assertFalse(boundary.acceptRead())
        assertTrue(boundary.prepareRead { true })
        assertTrue(boundary.acceptRead())
    }

    @Test fun pauseKeepsDrainingButResumeWakesTheReaderBeforeTheDrainTimeout() = runTest {
        val signals = CaptureSignalState({}, {})
        signals.pause()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { signals.awaitResumeOrDrain() }
        testScheduler.advanceTimeBy(120)
        assertFalse(waiting.isCompleted)
        runCurrent()
        assertTrue(waiting.isCompleted)
        val resumed = async(start = CoroutineStart.UNDISPATCHED) { signals.awaitResumeOrDrain() }
        signals.resume()
        runCurrent()
        assertTrue(resumed.isCompleted)
    }

    @Test fun pauseDuringBlockingReadRejectsPcmBeforeTheNextPausedLoop() {
        val signals = CaptureSignalState({}, {})
        var utteranceBoundaries = 0
        val boundary = CaptureAudioBoundary(signals) { utteranceBoundaries++ }
        assertTrue(boundary.prepareRead { true })
        signals.pause()
        assertFalse(boundary.acceptRead())
        assertEquals(1, utteranceBoundaries)
        assertFalse(boundary.prepareRead { true })
        assertEquals(1, utteranceBoundaries)
    }

    @Test fun pausedInitializationStartsOnResumeWithoutWaitingForTheNextPoll() = runTest {
        val signals = CaptureSignalState({}, {})
        val lifecycle = CaptureLifecycle(this)
        var starts = 0
        signals.pause()
        try {
            lifecycle.start { owner ->
                signals.startWhenResumed { owner.whenActive { starts++ } }
                awaitCancellation()
            }
            runCurrent()
            assertEquals(0, starts)
            testScheduler.advanceTimeBy(1)
            signals.resume()
            runCurrent()
            assertEquals(1, starts)
        } finally {
            lifecycle.stop()
        }
    }

    @Test fun stoppingPausedInitializationCannotStartAudioAfterResume() = runTest {
        val signals = CaptureSignalState({}, {})
        val lifecycle = CaptureLifecycle(this)
        var starts = 0
        var released = false
        signals.pause()
        lifecycle.start { owner ->
            try {
                signals.startWhenResumed { owner.whenActive { starts++ } }
            } finally { released = true }
        }
        runCurrent()
        lifecycle.stop()
        signals.resume()
        testScheduler.advanceTimeBy(120)
        runCurrent()
        assertEquals(0, starts)
        assertTrue(released)
    }
}
