package com.charles.livecaptionn

import com.charles.livecaptionn.speech.*
import com.charles.livecaptionn.service.CaptionTranslationQueue
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineSpeechPipelineTest {
    @Test fun quietSpeechAfterRepeatedMinutesOfSilenceIsPublishedWithoutRestarting() = runTest {
        val results = mutableListOf<SpeechResult>()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(FakeBackend(), FakeGate()), results::add,
            workerContext = StandardTestDispatcher(testScheduler), nowMs = { testScheduler.currentTime })
        val silence = pcm(1600, 0)
        try {
            repeat(2) { turn ->
                repeat(600) { pipeline.feed(silence) }
                runCurrent()
                assertEquals(turn, results.size)
                repeat(5) { pipeline.feed(pcm(1600, 80)) }
                repeat(10) { pipeline.feed(silence) }
                runCurrent()
                assertEquals(turn + 1, results.size)
            }
        } finally {
            pipeline.finish()
        }
    }

    @Test fun automaticLanguageIdentificationCannotDelayCaptionAndIsJoinedBeforeRelease() = runBlocking {
        val detectorStarted = CountDownLatch(1)
        val releaseDetector = CountDownLatch(1)
        val results = java.util.concurrent.CopyOnWriteArrayList<SpeechResult>()
        val languages = java.util.concurrent.CopyOnWriteArrayList<String?>()
        val backend = FakeBackend()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), results::add,
            sourceLanguageCode = "auto", detectLanguage = {
                detectorStarted.countDown()
                check(releaseDetector.await(5, TimeUnit.SECONDS))
                "ja"
            }, onLanguageIdentified = { _, language -> languages += language })
        pipeline.feed(pcm(128000))
        assertTrue(detectorStarted.await(3, TimeUnit.SECONDS))
        assertEquals(listOf("日本語1"), results.map { it.text })
        assertTrue(languages.isEmpty())
        val finishing = launch(Dispatchers.Default) { pipeline.finish() }
        assertEquals(0, backend.closed)
        releaseDetector.countDown()
        finishing.join()
        assertEquals(listOf("ja"), languages)
        assertEquals(1, backend.closed)
    }

    @Test fun stableSentenceIsPublishedDuringContinuousSpeechAndFinalDoesNotRepeatIt() = runTest {
        val backend = FakeBackend().apply {
            resultTexts = listOf("今日は晴れです", "今日は晴れです。散歩に", "今日は晴れです。散歩に行きます。")
        }
        val results = mutableListOf<SpeechResult>()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), results::add,
            workerContext = StandardTestDispatcher(testScheduler), sourceLanguageCode = "ja",
            nowMs = { testScheduler.currentTime })
        pipeline.feed(pcm(32000)); advanceTimeBy(301); runCurrent()
        assertTrue(results.isEmpty())
        pipeline.feed(pcm(32000)); advanceTimeBy(301); runCurrent()
        assertEquals(listOf("今日は晴れです。"), results.map { it.text })
        pipeline.finish()
        assertEquals(listOf("今日は晴れです。", "散歩に行きます。"), results.map { it.text })
        assertEquals(1, results.map { it.audioWindowId }.distinct().size)
        assertTrue(results.all { it.isFinal })
    }

    @Test fun stablePreviewReachesTranslationWithoutASecondIdleDelay() = runTest {
        val backend = FakeBackend().apply {
            resultTexts = listOf("今日は晴れです。", "今日は晴れです。散歩に", "今日は晴れです。散歩に行きます。")
        }
        val translationInputs = mutableListOf<String>()
        val translationQueue = CaptionTranslationQueue<SpeechResult>(backgroundScope) {
            translationInputs += it.text
        }
        val pipeline = OfflineSpeechPipeline(
            OfflineSttSession(backend, FakeGate()),
            onResult = { translationQueue.submitFinal(it) },
            workerContext = StandardTestDispatcher(testScheduler),
            nowMs = { testScheduler.currentTime },
        )
        try {
            advanceTimeBy(2_000)
            pipeline.feed(pcm(32_000))
            runCurrent()
            assertTrue(translationInputs.isEmpty())
            advanceTimeBy(2_000)
            pipeline.feed(pcm(32_000))
            runCurrent()
            assertEquals(listOf("今日は晴れです。"), translationInputs)
        } finally {
            pipeline.finish()
            translationQueue.finish()
        }
        assertEquals(listOf("今日は晴れです。", "散歩に行きます。"), translationInputs)
    }

    @Test fun videoChecksAnOpeningSentenceEarlierWithoutAddingAFourthPreview() = runTest {
        val decodes = mutableListOf<Long>()
        val backend = FakeBackend().apply {
            beforeDecode = { decodes += testScheduler.currentTime }
            resultTexts = listOf("All aboard.", "All aboard. Next", "All aboard. Next stop", "All aboard. Next stop Seoul.")
        }
        val captions = mutableListOf<Pair<Long, String>>()
        val pipeline = OfflineSpeechPipeline(
            OfflineSttSession(backend, FakeGate()), { captions += testScheduler.currentTime to it.text },
            workerContext = StandardTestDispatcher(testScheduler), nowMs = { testScheduler.currentTime },
            translateOfflineVideo = true
        )
        repeat(80) {
            advanceTimeBy(100)
            pipeline.feed(pcm(1_600))
            runCurrent()
        }
        pipeline.finish()
        assertEquals(listOf(3_000L to "All aboard.", 8_000L to "Next stop Seoul."), captions)
        assertEquals(listOf(2_000L, 3_000L, 6_000L, 8_000L), decodes)
    }

    @Test fun aChangedVideoHypothesisCannotPublishTheWrongOpeningOrLoseTheTail() = runTest {
        val backend = FakeBackend().apply {
            resultTexts = listOf("It is safe.", "It is not safe. Wait", "It is not safe. Wait here.")
        }
        val captions = mutableListOf<SpeechResult>()
        val pipeline = OfflineSpeechPipeline(
            OfflineSttSession(backend, FakeGate()), captions::add,
            workerContext = StandardTestDispatcher(testScheduler), nowMs = { testScheduler.currentTime },
            translateOfflineVideo = true
        )
        pipeline.feed(pcm(32_000))
        runCurrent()
        pipeline.feed(pcm(16_000))
        runCurrent()
        assertTrue(captions.isEmpty())
        pipeline.finish()
        assertEquals(listOf("It is not safe.\nWait here."), captions.map { it.text })
    }

    @Test fun onlyFastVideoWithACompleteSentenceCanUseTheEarlierCheck() = runTest {
        suspend fun decodeAt(
            first: String = "All aboard.", video: Boolean = true, workMs: Long = 0L,
            timing: OfflineSpeechTiming = OfflineSpeechTiming.BASELINE
        ): List<Int> {
            var elapsed = 0L
            var second = 0
            val decodes = mutableListOf<Int>()
            val backend = FakeBackend().apply {
                resultTexts = List(4) { first }
                beforeDecode = { decodes += second; elapsed += workMs }
            }
            val pipeline = OfflineSpeechPipeline(
                OfflineSttSession(backend, FakeGate()), {}, workerContext = StandardTestDispatcher(testScheduler),
                nowMs = { elapsed }, timing = timing, translateOfflineVideo = video
            )
            for (time in 1..8) {
                second = time
                elapsed += 1_000
                pipeline.feed(pcm(16_000))
                runCurrent()
            }
            pipeline.finish()
            return decodes
        }
        val baseline = listOf(2, 4, 6, 8)
        assertEquals(baseline, decodeAt(video = false))
        assertEquals(baseline, decodeAt(first = "Dr. Smith says"))
        assertEquals(baseline, decodeAt(first = "It costs 3."))
        assertEquals(baseline, decodeAt(timing = OfflineSpeechTiming.SHORT_PAUSE))
        assertEquals(listOf(4, 8), decodeAt(timing = OfflineSpeechTiming.FEWER_PREVIEWS))
        assertEquals(listOf(2, 3, 6, 8), decodeAt(first = "着きました。", workMs = 500))
        assertEquals(baseline, decodeAt(workMs = 501))
        assertEquals(listOf(2, 6, 8), decodeAt(workMs = 1_501))
        assertEquals(listOf(2, 8), decodeAt(workMs = 4_001))
    }

    @Test fun silenceBetweenWordsCannotReplaceNewSpeechForAnEarlyVideoCheck() = runTest {
        val backend = FakeBackend().apply { resultTexts = listOf("Go.", "Go. Now.") }
        val captions = mutableListOf<SpeechResult>()
        val pipeline = OfflineSpeechPipeline(
            OfflineSttSession(backend, FakeGate()), captions::add, workerContext = StandardTestDispatcher(testScheduler),
            nowMs = { testScheduler.currentTime }, translateOfflineVideo = true
        )
        pipeline.feed(pcm(32_000))
        runCurrent()
        pipeline.feed(pcm(14_400, 0))
        pipeline.feed(pcm(1_600))
        runCurrent()
        assertTrue(captions.isEmpty())
        pipeline.finish()
        assertEquals(listOf("Go.\nNow."), captions.map { it.text })
    }

    @Test fun earlyVideoCheckDoesNotCompeteWithAnApproachingSilenceBoundary() = runTest {
        val backend = FakeBackend().apply { resultTexts = listOf("Next stop.", "Next stop Seoul.") }
        val captions = mutableListOf<SpeechResult>()
        val pipeline = OfflineSpeechPipeline(
            OfflineSttSession(backend, FakeGate()), captions::add, workerContext = StandardTestDispatcher(testScheduler),
            nowMs = { testScheduler.currentTime }, translateOfflineVideo = true
        )
        pipeline.feed(pcm(32_000))
        runCurrent()
        pipeline.feed(pcm(8_000))
        pipeline.feed(pcm(8_000, 0))
        runCurrent()
        assertTrue(captions.isEmpty())
        assertTrue(pipeline.feed(pcm(8_000, 0)))
        pipeline.finish()
        assertEquals(listOf("Next stop Seoul."), captions.map { it.text })
        assertEquals(2, backend.decoded)
    }

    @Test fun silenceCloseToTheFinalBoundaryDoesNotStartACompetingPreview() = runTest {
        val backend = FakeBackend()
        val results = mutableListOf<SpeechResult>()
        val pipeline = OfflineSpeechPipeline(
            OfflineSttSession(backend, FakeGate()), results::add,
            workerContext = StandardTestDispatcher(testScheduler),
            nowMs = { testScheduler.currentTime },
        )
        try {
            pipeline.feed(pcm(19_200))
            pipeline.feed(pcm(12_800, amplitude = 0))
            advanceTimeBy(301)
            runCurrent()
            assertEquals(0, backend.decoded)
            pipeline.feed(pcm(3_200, amplitude = 0))
            runCurrent()
            assertEquals(listOf("日本語1"), results.map { it.text })
        } finally {
            pipeline.finish()
        }
    }

    @Test fun autoDetectionUsesOnlyTheExactSegmentsThatSurviveTheBoundedQueue() = runTest {
        val backend = FakeBackend()
        val results = mutableListOf<SpeechResult>()
        val detectedFirstSamples = mutableListOf<Int>()
        val detectedLengths = mutableListOf<Int>()
        val languages = mutableMapOf<Long, String?>()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), results::add,
            workerContext = StandardTestDispatcher(testScheduler), sourceLanguageCode = "auto",
            onLanguageIdentified = { id, language -> languages[id] = language },
            detectLanguage = { audio ->
                detectedLengths += audio.size
                val first = (pcmSamples(audio, audio.size).first() * 32768).toInt()
                detectedFirstSamples += first
                if (first == 1008) "ja" else "en"
            })
        repeat(10) { pipeline.feed(pcm(128000, 1000 + it)) }
        assertTrue(detectedFirstSamples.isEmpty())
        pipeline.finish()
        assertEquals(listOf(1008, 1009), backend.firstSamples)
        assertEquals(backend.firstSamples, detectedFirstSamples)
        assertEquals(listOf(256000, 256000), detectedLengths)
        assertEquals(listOf("ja", "en"), results.map { result -> result.audioWindowId?.let(languages::get) })
        assertEquals(listOf("日本語1", "日本語2"), results.map { it.text })
    }

    @Test fun failedOrUnknownDetectionCannotReuseThePreviousUtteranceLanguage() = runTest {
        val results = mutableListOf<SpeechResult>()
        var detections = 0
        val languages = mutableMapOf<Long, String?>()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(FakeBackend(), FakeGate()), results::add,
            workerContext = StandardTestDispatcher(testScheduler), sourceLanguageCode = "auto",
            onLanguageIdentified = { id, language -> languages[id] = language },
            detectLanguage = {
                when (++detections) { 1 -> "ja"; 2 -> error("detector unavailable"); else -> null }
            })
        repeat(3) { pipeline.feed(pcm(128000)); runCurrent() }
        pipeline.finish()
        assertEquals(listOf("ja", null, null), results.map { result -> result.audioWindowId?.let(languages::get) })
        assertNull(pipeline.failureMessage)
    }

    @Test fun manualModeDoesNotRunAutomaticDetector() = runTest {
        for (mode in listOf("ja", "en")) {
            val results = mutableListOf<SpeechResult>()
            var detections = 0
            val backend = FakeBackend()
            val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), results::add,
                workerContext = StandardTestDispatcher(testScheduler), sourceLanguageCode = mode,
                detectLanguage = { detections++; "fr" })
            pipeline.feed(pcm(128000))
            pipeline.finish()
            assertEquals(0, detections)
            assertEquals(listOf(if (mode == "ja") "Japanese" else "English"), backend.forcedLanguages)
            assertNull(results.single().detectedLanguageCode)
        }
    }

    @Test fun detectorIsNotRunForBlankOrDiscardedRecognition() = runTest {
        for (limited in listOf(false, true)) {
            var detections = 0
            val backend = FakeBackend().apply { outputLimitOnce = limited; blankResult = !limited }
            val results = mutableListOf<SpeechResult>()
            val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), results::add,
                workerContext = StandardTestDispatcher(testScheduler), sourceLanguageCode = "auto",
                detectLanguage = { detections++; "ja" })
            pipeline.feed(pcm(128000))
            pipeline.finish()
            assertEquals(0, detections)
            assertTrue(results.isEmpty())
        }
    }

    @Test fun outputLimitSkipsOnlyThatResultAndNextSegmentStillCompletes() = runTest {
        val backend = FakeBackend().apply { outputLimitOnce = true }
        val results = mutableListOf<SpeechResult>()
        val processing = mutableListOf<Boolean>()
        var limited = 0
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), results::add,
            workerContext = StandardTestDispatcher(testScheduler), onProcessing = processing::add,
            onRecognitionLimit = { limited++ })
        pipeline.feed(pcm(128000))
        runCurrent()
        pipeline.feed(pcm(128000))
        pipeline.finish()
        assertEquals(1, limited)
        assertEquals(listOf("日本語2"), results.map { it.text })
        assertTrue(results.all { it.isFinal })
        assertNull(pipeline.failureMessage)
        assertEquals(listOf(true, false, true, false), processing)
        assertEquals(1, backend.closed)
    }

    @Test fun pauseDuringNativeDecodeInvalidatesOldWorkWithoutClosingTheSession() = runTest {
        val signals = CaptureSignalState({}, {})
        val backend = FakeBackend().apply {
            beforeDecode = {
                if (decoded == 1) {
                    signals.pause()
                    signals.resume()
                }
            }
        }
        val results = mutableListOf<SpeechResult>()
        val detected = mutableListOf<Long>()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), results::add,
            workerContext = StandardTestDispatcher(testScheduler), capture = signals,
            detectLanguage = { "en" }, onLanguageIdentified = { id, _ -> detected += id })
        pipeline.feed(pcm(128000, 1000))
        pipeline.feed(pcm(128000, 2000))
        runCurrent()
        assertTrue(results.isEmpty())
        assertTrue(detected.isEmpty())
        assertEquals(1, backend.decoded)
        pipeline.pauseBoundary()
        pipeline.feed(pcm(128000, 3000))
        pipeline.finish()
        assertEquals(listOf(1000, 3000), backend.firstSamples)
        assertEquals("日本語2", results.single().text)
        assertEquals(results.single().audioWindowId, detected.single())
        assertEquals(1, backend.closed)
    }

    @Test fun pausedTailCannotLeakIntoANewCapturePeriodOrTheStopDrain() = runTest {
        val signals = CaptureSignalState({}, {})
        val backend = FakeBackend()
        val results = mutableListOf<SpeechResult>()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), results::add,
            workerContext = StandardTestDispatcher(testScheduler), capture = signals)
        pipeline.feed(pcm(16000, 1000))
        signals.pause()
        pipeline.pauseBoundary()
        signals.resume()
        assertFalse(pipeline.feed(pcm(128000, 2000), generation = 0))
        pipeline.feed(pcm(128000, 3000))
        runCurrent()
        pipeline.feed(pcm(16000, 4000))
        signals.pause()
        pipeline.finish()
        assertEquals(listOf(3000), backend.firstSamples)
        assertEquals(1, results.size)
    }

    @Test fun sharedCaptureBoundaryDropsPausedPcmAndKeepsSeparateUtterances() = runTest {
        val backend = FakeBackend()
        val results = mutableListOf<SpeechResult>()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), results::add,
            workerContext = StandardTestDispatcher(testScheduler))
        val signals = CaptureSignalState({}, {})
        val boundary = CaptureAudioBoundary(signals) { pipeline.pauseBoundary() }
        assertTrue(boundary.prepareRead { error("No paused audio yet") })
        assertTrue(boundary.acceptRead())
        pipeline.feed(pcm(6400, 1000))
        assertTrue(boundary.prepareRead { error("No paused audio yet") })
        signals.pause(); signals.resume()
        if (boundary.acceptRead()) pipeline.feed(pcm(3200, 3000))
        var discardedPausedAudio = false
        assertTrue(boundary.prepareRead { discardedPausedAudio = true; true })
        assertTrue(discardedPausedAudio)
        assertTrue(boundary.acceptRead())
        pipeline.feed(pcm(9600, 2000))
        pipeline.finish()
        assertEquals(listOf(1000, 2000), backend.firstSamples)
        assertEquals(listOf(14400, 17600), backend.sampleCounts)
        assertEquals(2, results.size)
        assertTrue(results.all { it.isFinal })
    }

    @Test fun processingTracksNativeDecodeAndAlwaysClearsAfterFailure() = runTest {
        for (fails in listOf(false, true)) {
            val events = mutableListOf<Boolean>()
            val backend = FakeBackend().apply {
                throwOnDecode = fails
                beforeDecode = { assertEquals(listOf(true), events) }
            }
            val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), {},
                workerContext = StandardTestDispatcher(testScheduler), onProcessing = events::add)
            pipeline.feed(pcm(128000))
            assertTrue(events.isEmpty())
            try { pipeline.finish() } catch (failure: IllegalStateException) { assertTrue(fails) }
            assertEquals(listOf(true, false), events)
            assertEquals(1, backend.closed)
        }
    }

    @Test fun feedDoesNotDecodeInCallerAndFinishDrainsOnlyFinalResults() = runTest {
        val backend = FakeBackend()
        val results = mutableListOf<SpeechResult>()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), results::add,
            workerContext = StandardTestDispatcher(testScheduler))
        assertTrue(pipeline.feed(pcm(128000)))
        assertEquals(0, backend.decoded)
        pipeline.finish()
        assertEquals(listOf("日本語1"), results.map { it.text })
        assertTrue(results.all { it.isFinal })
        assertEquals(1, backend.closed)
    }

    @Test fun slowAsrRetainsOnlyTwoNewestPendingSegments() = runTest {
        val backend = FakeBackend()
        val results = mutableListOf<SpeechResult>()
        var skipped = 0
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), results::add,
            onSkippedAudio = { skipped++ }, workerContext = StandardTestDispatcher(testScheduler))
        repeat(10) { pipeline.feed(pcm(128000, 1000 + it)) }
        assertEquals(8, skipped)
        pipeline.finish()
        assertEquals(listOf(1008, 1009), backend.firstSamples)
        assertEquals(2, results.size)
    }

    @Test fun pauseAndResumeDoNotMixAudio() = runTest {
        val backend = FakeBackend()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), {},
            workerContext = StandardTestDispatcher(testScheduler))
        pipeline.feed(pcm(16000, 1000))
        pipeline.pauseBoundary()
        pipeline.feed(pcm(16000, 2000))
        pipeline.finish()
        assertEquals(listOf(1000, 2000), backend.firstSamples)
        assertEquals(listOf(24000, 24000), backend.sampleCounts)
    }

    @Test fun finishDecodesTheShortTailAfterAnEightSecondSegment() = runTest {
        val backend = FakeBackend()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), {},
            workerContext = StandardTestDispatcher(testScheduler))
        pipeline.feed(pcm(128000, 1000) + pcm(1600, 2000))
        pipeline.finish()
        assertEquals(listOf(1000, 2000), backend.firstSamples)
        assertEquals(listOf(136000, 9600), backend.sampleCounts)
        assertEquals(1, backend.closed)
    }

    @Test fun silenceAndRejectedSpeechCannotHallucinateCaptions() = runTest {
        val backend = FakeBackend()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate(false)), {},
            workerContext = StandardTestDispatcher(testScheduler))
        repeat(100) { pipeline.feed(pcm(1600, 0)); pipeline.feed(pcm(1600, 5000)) }
        pipeline.finish()
        assertEquals(0, backend.decoded)
    }

    @Test fun decodeFailureStopsMoreWorkAndIsReportedOnceWhileCapturing() = runTest {
        val backend = FakeBackend().apply { throwOnDecode = true }
        val failures = mutableListOf<String>()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), {},
            onFailure = failures::add, workerContext = StandardTestDispatcher(testScheduler))
        pipeline.feed(pcm(128000))
        runCurrent()
        pipeline.feed(pcm(128000))
        runCurrent()
        assertNotNull(pipeline.failureMessage)
        assertEquals(1, failures.size)
        try { pipeline.finish(); fail("Stored decode failure must reach stop") } catch (_: IllegalStateException) {}
        assertEquals(1, backend.decoded)
        assertEquals(1, backend.closed)
    }

    @Test fun finishClosesOnceAndNoFeedAfterItStartsIsAccepted() = runTest {
        val backend = FakeBackend()
        val gate = FakeGate()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, gate), {},
            workerContext = StandardTestDispatcher(testScheduler))
        pipeline.feed(pcm(16000))
        pipeline.finish()
        pipeline.finish()
        assertFalse(pipeline.feed(pcm(128000)))
        assertEquals(1, backend.decoded)
        assertEquals(1, backend.closed)
        assertEquals(1, gate.closed)
    }

    @Test fun cancelDuringFinishStillWaitsForNativeDecodeBeforeClose() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val backend = FakeBackend().apply { beforeDecode = { started.countDown(); check(release.await(5, TimeUnit.SECONDS)) } }
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), {})
        pipeline.feed(pcm(128000))
        assertTrue(started.await(3, TimeUnit.SECONDS))
        val finish = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { pipeline.finish() }
        finish.cancel()
        assertEquals(0, backend.closed)
        release.countDown()
        finish.join()
        assertEquals(1, backend.closed)
        assertEquals(0, backend.closedDuringDecode)
    }

    @Test fun failureWhileDrainingDeliberateStopDoesNotRaiseCaptureError() = runTest {
        val backend = FakeBackend().apply { throwOnDecode = true }
        val failures = mutableListOf<String>()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), {},
            onFailure = failures::add, workerContext = StandardTestDispatcher(testScheduler))
        pipeline.feed(pcm(128000))
        try { pipeline.finish(); fail("A failed final decode must reach the stop caller") } catch (_: IllegalStateException) {}
        assertTrue(failures.isEmpty())
        assertEquals(1, backend.closed)
        try { pipeline.finish(); fail("Repeated stop must retain failure") } catch (_: IllegalStateException) {}
        assertEquals(1, backend.closed)
    }

    @Test fun emptyNativeResultDoesNotCreateCaption() = runTest {
        val backend = FakeBackend().apply { blankResult = true }
        val results = mutableListOf<SpeechResult>()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), results::add,
            workerContext = StandardTestDispatcher(testScheduler))
        pipeline.feed(pcm(128000))
        pipeline.finish()
        assertTrue(results.isEmpty())
        assertEquals(1, backend.decoded)
    }

    @Test fun concurrentFinishesShareDrainAndCloseExactlyOnce() = runTest {
        val backend = FakeBackend()
        val pipeline = OfflineSpeechPipeline(OfflineSttSession(backend, FakeGate()), {},
            workerContext = StandardTestDispatcher(testScheduler))
        pipeline.feed(pcm(16000))
        coroutineScope { launch { pipeline.finish() }; launch { pipeline.finish() } }
        assertEquals(1, backend.closed)
        assertEquals(1, backend.decoded)
    }

    @Test fun fatalMessageIsPublishedBeforeErrorStatusAndEarlierFailureIsPreserved() {
        var message: String? = null
        val events = mutableListOf<RecognitionStatus>()
        val signals = CaptureSignalState({ message = it }, onStatus = { status ->
            if (status == RecognitionStatus.ERROR) assertEquals("capture failed", message)
            events.add(status)
        })
        signals.fail("capture failed")
        signals.fail("tail failed")
        signals.hint(null)
        signals.listening()
        signals.pause()
        signals.resume()
        assertEquals("capture failed", signals.stopped())
        assertEquals("capture failed", message)
        assertTrue(events.all { it == RecognitionStatus.ERROR })
    }

    @Test fun successClearAndFatalPublicationShareOneLock() {
        val clearEntered = CountDownLatch(1)
        val releaseClear = CountDownLatch(1)
        val failureDone = CountDownLatch(1)
        var message: String? = "initial"
        val signals = CaptureSignalState({ value ->
            if (value == null) { clearEntered.countDown(); check(releaseClear.await(3, TimeUnit.SECONDS)) }
            message = value
        }, {})
        val clearing = Thread { signals.hint(null) }.apply { start() }
        assertTrue(clearEntered.await(2, TimeUnit.SECONDS))
        val failing = Thread { signals.fail("decoder failed"); failureDone.countDown() }.apply { start() }
        val completedBeforeClear = failureDone.await(100, TimeUnit.MILLISECONDS)
        releaseClear.countDown()
        clearing.join(2000); failing.join(2000)
        assertFalse(completedBeforeClear)
        assertEquals("decoder failed", message)
    }

    @Test fun resumeDuringPausedDelayMustDiscardUnreadPcmBeforeCaptureContinues() {
        val signals = CaptureSignalState({}, {})
        val boundary = ResumeAudioBoundary(signals.resumeGeneration)
        signals.pause()
        // Audio continues entering the recorder after a paused-loop drain.
        val unread = java.util.ArrayDeque(listOf(3200, 6400, 0))
        signals.resume()
        assertFalse(boundary.isCurrent(signals.resumeGeneration))
        var discarded = 0
        assertTrue(boundary.ensureCurrent(signals.resumeGeneration) {
            while (true) {
                val read = unread.removeFirst()
                if (read == 0) break
                discarded += read
            }
            true
        })
        assertEquals(9600, discarded)
        assertTrue(boundary.isCurrent(signals.resumeGeneration))
    }

    @Test fun incompleteResumeDrainCannotMarkStaleRecorderCurrent() {
        val boundary = ResumeAudioBoundary(0)
        assertFalse(boundary.ensureCurrent(1) { false })
        assertFalse(boundary.isCurrent(1))
        assertTrue(boundary.ensureCurrent(1) { true })
        assertTrue(boundary.isCurrent(1))
        var redrained = false
        boundary.ensureCurrent(1) { redrained = true; true }
        assertFalse(redrained)
    }

    @Test fun pauseAndResumeDuringInFlightReadInvalidateThatRead() {
        val signals = CaptureSignalState({}, {})
        val boundary = ResumeAudioBoundary(signals.resumeGeneration)
        val generationWhenReadStarted = signals.resumeGeneration
        signals.pause(); signals.resume()
        assertNotEquals(generationWhenReadStarted, signals.resumeGeneration)
        assertFalse(boundary.isCurrent(signals.resumeGeneration))
    }

    private class FakeGate(private val speech: Boolean = true) : SpeechGate {
        var closed = 0
        override fun isSpeech(pcm: ByteArray, length: Int) = speech
        override fun reset() {}
        override fun close() { closed++ }
    }
    private class FakeBackend : OfflineRecognizerBackend {
        var decoded = 0
        var closed = 0
        var inDecode = false
        var closedDuringDecode = 0
        var throwOnDecode = false
        var blankResult = false
        var outputLimitOnce = false
        var resultTexts: List<String>? = null
        var beforeDecode: () -> Unit = {}
        val firstSamples = mutableListOf<Int>()
        val forcedLanguages = mutableListOf<String>()
        val sampleCounts = mutableListOf<Int>()
        private var samples = FloatArray(0)
        override fun createStream() = object : OfflineRecognizerStream {
            override fun setOption(name: String, value: String) { if (name == "language") forcedLanguages += value }
            override fun acceptWaveform(samples: FloatArray, sampleRate: Int) { this@FakeBackend.samples = samples }
            override fun close() {}
        }
        override fun decode(stream: OfflineRecognizerStream) {
            inDecode = true
            try {
                decoded++
                beforeDecode()
                if (throwOnDecode) error("decode failed")
                firstSamples.add((samples.first() * 32768).toInt())
                sampleCounts.add(samples.size)
            } finally { inDecode = false }
        }
        override fun result(stream: OfflineRecognizerStream): String {
            if (outputLimitOnce && decoded == 1) throw RecognitionOutputLimitException()
            return if (blankResult) "" else resultTexts?.getOrNull(decoded - 1) ?: "日本語$decoded"
        }
        override fun close() { if (inDecode) closedDuringDecode++; closed++ }
    }
    private fun pcm(samples: Int, amplitude: Int = 1000) = ByteArray(samples * 2).also { bytes ->
        repeat(samples) { index -> bytes[index * 2] = amplitude.toByte(); bytes[index * 2 + 1] = (amplitude shr 8).toByte() }
    }
}
