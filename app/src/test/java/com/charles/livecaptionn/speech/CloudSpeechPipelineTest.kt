package com.charles.livecaptionn.speech

import com.charles.livecaptionn.cloud.CloudCaptionEvent
import com.charles.livecaptionn.cloud.CloudCaptionSession
import com.charles.livecaptionn.cloud.CloudCaptionTask
import com.charles.livecaptionn.cloud.OpenAiRealtimeProtocol
import com.charles.livecaptionn.cloud.RELAY_STARTUP_TIMEOUT_MS
import com.charles.livecaptionn.settings.AudioSource
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CloudSpeechPipelineTest {
    private class Link(val send: (CloudCaptionEvent) -> Unit) : CloudCaptionSession {
        var aborted = false
        var frames = 0
        override var failureCode: String? = null
        override fun start() = true
        override fun offerPcm(bytes: ByteArray, length: Int): Boolean {
            if (failureCode != null) return false
            frames++
            return true
        }
        override suspend fun finish(): Boolean {
            send(CloudCaptionEvent.Closed)
            return true
        }
        override fun abort() { aborted = true }
    }

    private val links = mutableListOf<Link>()
    private val messages = mutableListOf<String>()
    private val finalized = mutableListOf<Pair<Long, String>>()
    private val stalls = mutableListOf<Boolean>()
    private val errors = mutableListOf<String>()
    private var draftsCleared = 0
    private var lineId = 0L
    private val scope = TestScope()
    private val pipeline = CloudSpeechPipeline(
        createSession = { _, _, callback -> Link(callback).also { links += it } },
        task = CloudCaptionTask.TRANSLATE,
        language = "auto",
        nextId = { ++lineId },
        publish = { id, text, final ->
            messages += text
            if (final) finalized += id to text
        },
        discardDrafts = { draftsCleared++ },
        onResponseStall = stalls::add,
        onFailure = errors::add,
        nowMs = { scope.testScheduler.currentTime }
    )

    @Test fun videoTranslationDelivers200msWithOneLookaheadSampleAndDrainsAllAudio() = scope.runTest {
        val input = ByteArray(32_000) { if (it % 4 == 2) 90 else 0 } // Alternating samples 0, 90.
        val pcm = ByteArrayOutputStream()
        val reachedSamples = mutableListOf<Int>()
        val link = connected()
        var offset = 0
        while (offset < input.size) {
            val end = minOf(offset + pipeline.captureBytes(AudioSource.SYSTEM), input.size)
            val frame = input.copyOfRange(offset, end)
            assertTrue(pipeline.offerPcm(frame, frame.size))
            val message = decoder.offerPcm(frame, frame.size).outbound.single()
            pcm.write(Base64.getDecoder().decode(JSONObject(message).getString("audio")))
            // 200 ms at 24 kHz is 9,600 bytes. Measure input samples, not rounded milliseconds.
            if (pcm.size() >= (reachedSamples.size + 1) * 9_600) reachedSamples += end / 2
            offset = end
        }
        val tail = decoder.finishInput().outbound.first()
        pcm.write(Base64.getDecoder().decode(JSONObject(tail).getString("audio")))
        assertEquals(listOf(3_201, 6_401, 9_601, 12_801), reachedSamples)
        assertEquals(50, link.frames)
        // 0, 90 at 16 kHz becomes 0, 60, 60 at 24 kHz. The last sample is held at stop.
        val expected = ByteArray(48_000) { if (it % 2 == 0 && it % 6 != 0) 60 else 0 }
        expected[47_998] = 90
        assertArrayEquals(expected, pcm.toByteArray())
        pipeline.abort()
    }

    @Test fun aShortVideoReadDoesNotShiftAllFollowingTranslationWindows() = scope.runTest {
        connected()
        val frame = ByteArray(3_200) { 7 }
        var sent = 0
        var delivered = 0
        val reachedSamples = mutableListOf<Int>()
        repeat(22) { index ->
            val read = if (index == 0) 512 else pipeline.captureBytes(AudioSource.SYSTEM)
            assertTrue(pipeline.offerPcm(frame, read))
            val message = decoder.offerPcm(frame, read).outbound.single()
            delivered += Base64.getDecoder().decode(JSONObject(message).getString("audio")).size
            sent += read
            if (delivered >= (reachedSamples.size + 1) * 9_600) reachedSamples += sent / 2
        }
        assertEquals(listOf(3_201, 6_401), reachedSamples)
        pipeline.abort()
    }

    @Test fun onlyFreshVideoStreamsNeedLookaheadAndShortReadsUseActualBytes() = scope.runTest {
        val frame = ByteArray(3_200)
        fun checkFreshVideo() {
            assertEquals(642, pipeline.captureBytes(AudioSource.SYSTEM))
            assertTrue(pipeline.offerPcm(frame, 640)) // short read exactly on the old boundary
            assertEquals(642, pipeline.captureBytes(AudioSource.SYSTEM))
            assertTrue(pipeline.offerPcm(frame, 642))
            assertEquals(640, pipeline.captureBytes(AudioSource.SYSTEM))
        }
        connected()
        checkFreshVideo()
        pipeline.pause()
        assertFalse(pipeline.offerPcm(frame, 640))
        pipeline.resume()
        connected()
        checkFreshVideo()
        pipeline.networkChanged()
        val retry = async { pipeline.awaitReady() }
        testScheduler.advanceTimeBy(501)
        links.last().send(CloudCaptionEvent.Ready)
        assertTrue(retry.await())
        checkFreshVideo()
        pipeline.abort()
        val transcription = CloudSpeechPipeline(
            createSession = { _, _, callback -> Link(callback) }, task = CloudCaptionTask.TRANSCRIBE,
            language = "auto", nextId = { ++lineId }, publish = { _, _, _ -> },
            discardDrafts = {}, onFailure = errors::add
        )
        assertEquals(3_200, transcription.captureBytes(AudioSource.SYSTEM))
        assertEquals(3_200, transcription.captureBytes(AudioSource.MIC))
        assertTrue(errors.isEmpty())
    }

    @Test fun microphoneTranslationKeepsItsCadenceAndPublishesEachPartialWithoutWaiting() = scope.runTest {
        val ready = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        val link = links.single()
        link.send(CloudCaptionEvent.Ready)
        assertTrue(ready.await())
        val frame = ByteArray(3_200)
        var delivered = 0
        repeat(25) { index ->
            val read = pipeline.captureBytes(AudioSource.MIC)
            assertEquals(if (index == 0) 1_282 else 1_280, read)
            assertTrue(pipeline.offerPcm(frame, read))
            val message = decoder.offerPcm(frame, read).outbound.single()
            delivered += Base64.getDecoder().decode(JSONObject(message).getString("audio")).size
            if (index % 5 == 4) assertTrue(delivered >= (index / 5 + 1) * 9_600)
            testScheduler.advanceTimeBy(40)
            if (index % 5 == 0) {
                link.send(CloudCaptionEvent.Delta("새", null))
                assertEquals("새".repeat(index / 5 + 1), messages.last())
            }
        }
        assertEquals(1000L, testScheduler.currentTime)
        assertEquals(25, link.frames)
        pipeline.abort()
    }

    @Test fun slowRelayStartupWaitsWithoutResendingOrStartingAudio() = scope.runTest {
        val ready = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        val first = links.single()
        testScheduler.advanceTimeBy(RELAY_STARTUP_TIMEOUT_MS)
        assertFalse(first.aborted)
        assertFalse(pipeline.offerPcm(ByteArray(2), 2))
        first.send(CloudCaptionEvent.Ready)
        assertTrue(ready.await())
        assertTrue(pipeline.offerPcm(ByteArray(2), 2))
        assertEquals(1, links.size)
        assertTrue(errors.isEmpty())
        pipeline.pause()
    }

    @Test fun pauseDiscardsPendingAudioAndRejectsOldCallbacksEvenAfterResume() = scope.runTest {
        val first = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        val old = links.single()
        assertFalse(pipeline.offerPcm(ByteArray(2), 2))
        old.send(CloudCaptionEvent.Ready)
        assertTrue(first.await())
        assertTrue(pipeline.offerPcm(ByteArray(2), 2))
        pipeline.pause()
        assertTrue(old.aborted)
        assertEquals(1, draftsCleared)
        assertFalse(pipeline.offerPcm(ByteArray(2), 2))
        assertFalse(pipeline.awaitReady())
        pipeline.resume()
        val second = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        val fresh = links.last()
        assertNotSame(old, fresh)
        fresh.send(CloudCaptionEvent.Ready)
        assertTrue(second.await())
        old.send(CloudCaptionEvent.Delta("이전", null))
        old.send(CloudCaptionEvent.Error("connection"))
        assertTrue(pipeline.offerPcm(ByteArray(2), 2))
        assertEquals(listOf(1, 1), links.map { it.frames })
        assertTrue(messages.isEmpty())
        assertTrue(errors.isEmpty())
        pipeline.endInput()
        pipeline.resume()
        assertFalse(pipeline.offerPcm(ByteArray(2), 2))
        assertTrue(pipeline.finish())
        assertFalse(pipeline.awaitReady())
    }

    @Test fun aDisconnectAfterStopCannotBeCountedAsSuccessfulFinalization() = scope.runTest {
        val ready = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        links.single().send(CloudCaptionEvent.Ready)
        assertTrue(ready.await())
        pipeline.endInput()
        links.single().send(CloudCaptionEvent.Error("connection"))
        assertFalse(pipeline.finish())
        assertTrue(links.single().aborted)
        assertTrue(errors.isEmpty())
        assertTrue(draftsCleared > 0)
    }

    @Test fun onlyMeteredAccountExhaustionClaimsThatTimeRanOut() {
        assertTrue(cloudErrorMessage("time_exhausted", metered = true).contains("모두 사용"))
        assertFalse(cloudErrorMessage("time_exhausted").contains("모두 사용"))
        assertFalse(cloudErrorMessage("quota", metered = true).contains("모두 사용"))
        assertFalse(cloudErrorMessage("quota").contains("시간"))
        assertTrue(cloudErrorMessage("busy", metered = true).contains("다른 작업"))
        assertEquals(cloudErrorMessage("server"), cloudErrorMessage("server", metered = true))
    }

    @Test fun aRepeatedEmptyResponseDoesNotTriggerAnAutomaticRetry() = scope.runTest {
        val link = connected()
        link.send(CloudCaptionEvent.Error("audio_wait"))
        assertFalse(pipeline.isReady)
        assertFalse(pipeline.retryIfDelayed())
        assertTrue(cloudErrorMessage("audio_wait", metered = true).contains("1분"))
    }

    @Test fun aProtectedFirstCaptionTimeoutIsTerminalAndOnlyItsNoticePromisesNoDebit() = scope.runTest {
        val link = connected()
        capture(8_100)
        link.send(CloudCaptionEvent.Error("no_caption"))
        assertFalse(pipeline.isReady)
        assertFalse(pipeline.retryIfDelayed())
        assertFalse(pipeline.awaitReady())
        assertEquals(1, links.size)
        assertTrue(errors.single().contains("첫 자막"))
        assertFalse(errors.single().contains("차감"))
        val message = cloudErrorMessage("no_caption", metered = true)
        assertTrue(message.contains("첫 자막"))
        assertTrue(message.contains("이번 연결 시간은 차감되지 않았습니다"))
        for (code in listOf("connection", "server", "quota", "time_exhausted", "upstream")) {
            assertFalse(cloudErrorMessage(code, metered = true).contains("차감"))
        }
    }

    @Test fun terminalErrorsGiveRecoveryActionsWithoutAskingUsersForCredentials() = scope.runTest {
        val ready = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        links.single().send(CloudCaptionEvent.Error("quota"))
        assertFalse(ready.await())
        assertTrue(errors.single().contains("사용량"))
        pipeline.resume()
        assertFalse(pipeline.awaitReady())
        assertEquals(1, links.size)
        assertTrue(cloudErrorMessage("upstream").contains("잠시"))
        assertTrue(cloudErrorMessage("connection").contains("네트워크"))
        assertFalse(cloudErrorMessage("auth").contains("키"))
        assertFalse(cloudErrorMessage("unknown-provider-detail").contains("unknown-provider-detail"))
    }

    @Test fun transientFailureReplacesTheSocketButNeverReplaysAudioOrLateCaptions() = scope.runTest {
        val old = connected()
        assertTrue(pipeline.offerPcm(ByteArray(2), 2))
        old.send(CloudCaptionEvent.Delta("완료! 임시", null))
        old.send(CloudCaptionEvent.Error("backpressure"))
        assertTrue(old.aborted)
        assertEquals(1, draftsCleared)
        assertFalse(pipeline.offerPcm(ByteArray(2), 2))
        assertTrue(errors.isEmpty())
        val recovery = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        testScheduler.advanceTimeBy(500)
        assertEquals(1, links.size)
        testScheduler.runCurrent()
        val fresh = links.last()
        assertNotSame(old, fresh)
        fresh.send(CloudCaptionEvent.Ready)
        assertTrue(recovery.await())
        old.send(CloudCaptionEvent.Delta("유실", null))
        old.send(CloudCaptionEvent.Error("auth"))
        fresh.send(CloudCaptionEvent.Delta("새 자막!", null))
        assertEquals(listOf(1, 0), links.map { it.frames })
        assertTrue(pipeline.offerPcm(ByteArray(2), 2))
        assertEquals(listOf(1, 1), links.map { it.frames })
        assertEquals(listOf("완료!", "임시", "새 자막!"), messages)
        assertTrue(errors.isEmpty())
    }

    private suspend fun TestScope.connected(): Link {
        val start = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        val link = links.last()
        link.send(CloudCaptionEvent.Ready)
        assertTrue(start.await())
        return link
    }

    // Exercise both the wire decoder and capture owner. An open socket can send
    // text continuously even when its translation clock falls behind the input.
    private val decoder = OpenAiRealtimeProtocol(CloudCaptionTask.TRANSLATE, "auto")
        .apply { receive("""{"type":"session.updated"}""") }

    private fun Link.caption(text: String, time: String) {
        val json = """{"type":"session.output_transcript.delta","delta":"$text","elapsed_ms":$time}"""
        decoder.receive(json).events.forEach(send)
    }

    private fun TestScope.capture(ms: Int, silent: Boolean = false) {
        val audio = ByteArray(3_200) { if (silent) 0 else 4 }
        repeat(ms / 20) {
            testScheduler.advanceTimeBy(20)
            assertTrue(pipeline.offerPcm(audio, pipeline.captureBytes(AudioSource.SYSTEM)))
        }
    }

    @Test fun accumulatingLagResyncsAtSentenceBreakAndRejectsLateCallbacks() = scope.runTest {
        val old = connected()
        capture(2_000)
        old.caption("먼저!", "1200")
        capture(4_000)
        old.caption("기차는", "3000")
        capture(1_000)
        old.caption(" 30분", "3600")
        capture(1_000)
        old.caption(" 뒤에", "4200")
        assertTrue(pipeline.isReady)
        capture(400)
        old.caption(" 출발합니다!", "4400")
        assertFalse(pipeline.isReady)
        assertTrue(old.aborted)
        assertEquals("기차는 30분 뒤에 출발합니다!", messages.last())
        val recovery = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        // A planned handover needn't spend the first 500 ms in network failure backoff.
        val fresh = links.last()
        assertNotSame(old, fresh)
        fresh.send(CloudCaptionEvent.Ready)
        assertTrue(recovery.await())
        old.caption("이전 연결", "4600")
        assertEquals(0, fresh.frames)
        capture(800)
        fresh.caption("지금!", "400")
        assertEquals(listOf("기차는 30분 뒤에 출발합니다!", "지금!"), messages.takeLast(2))
        assertTrue(errors.isEmpty())
        pipeline.abort()
    }

    @Test fun theFirstSevereSampleDoesNotSplitANumberOrNegation() = scope.runTest {
        val link = connected()
        capture(5_000)
        for ((word, offset) in listOf("계산" to 2000, " 결과" to 2800, "는" to 3600, " 약" to 4400)) {
            link.caption(word, offset.toString())
            capture(1_000)
        }
        link.caption(" 3.", "4600")
        capture(1_000)
        link.caption("14가", "4800")
        capture(400)
        link.caption(" 아닙니다.", "9600")
        assertTrue(pipeline.isReady)
        assertEquals("계산 결과는 약 3.14가 아닙니다.", messages.last())
        pipeline.abort()
    }

    @Test fun fiveMinutesOfContinuousSpeechIncludingShortStallsKeepEverySentence() = scope.runTest {
        val link = connected()
        repeat(300) { second ->
            capture(1_000)
            // Delayed packets catch up in a burst without skipping decimal or negative words.
            if (second % 30 == 0 && second != 0) {
                for (late in 3 downTo 1) link.caption("늦은 대사!", ((second - late) * 1000).toString())
            }
            if (second % 30 < 27 || second >= 297) {
                link.caption("3.", (second * 1000).toString())
                link.caption("14가 아닙니다!", (second * 1000).toString())
            }
        }
        assertEquals(15_000, link.frames)
        assertEquals(300, messages.count { it.endsWith("!") })
        assertEquals(273, messages.count { it == "3.14가 아닙니다!" })
        assertTrue(pipeline.isReady)
        assertEquals(0, draftsCleared)
        pipeline.abort()
    }

    @Test fun stopDrainAndDelayedCallbacksCannotRestartCapture() = scope.runTest {
        val link = connected()
        capture(6_000)
        link.caption("지금", "1000")
        capture(1_000)
        link.caption(" 출발하지", "1600")
        capture(1_000)
        pipeline.endInput()
        link.caption(" 마세요!", "2200")
        assertTrue(pipeline.finish())
        assertEquals("지금 출발하지 마세요!", messages.last())
        assertEquals(1, links.size)
        assertFalse(pipeline.awaitReady())
    }

    @Test fun repeatedOffsetsStallsAndMissingTimingDoNotCostAnyText() = scope.runTest {
        val link = connected()
        capture(7_000)
        for (time in listOf("200", "200", "200", "200", "null", "\"200\"", "-1", "1.5", "999999")) {
            link.caption("아", time)
            capture(800)
        }
        link.caption("니에요!", "14000")
        assertEquals("아".repeat(9) + "니에요!", messages.last())
        assertTrue(pipeline.isReady)
        pipeline.abort()
    }

    @Test fun catchingUpAndLateWordsDuringSilenceNeverCauseAReset() = scope.runTest {
        val link = connected()
        capture(8_000)
        for (time in listOf(1000, 3000, 5000, 7000, 9000, 11000)) {
            link.caption("맞아요!", time.toString())
            capture(1_000)
        }
        capture(7_000, silent = true)
        repeat(6) {
            link.caption("다음!", (12000 + it * 600).toString())
            capture(800, silent = true)
        }
        assertEquals(12, messages.size)
        assertTrue(pipeline.isReady)
        pipeline.abort()
    }

    @Test fun persistentFiveSecondLagWithoutPunctuationCannotGrowIndefinitely() = scope.runTest {
        val link = connected()
        capture(6_000)
        repeat(7) {
            if (!pipeline.isReady) return@repeat
            link.caption("계속", (1000 + it * 600).toString())
            if (pipeline.isReady) capture(800)
        }
        assertFalse(pipeline.isReady)
        assertEquals(1, draftsCleared)
        val newLink = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        testScheduler.advanceTimeBy(501)
        val second = links.last()
        second.send(CloudCaptionEvent.Ready)
        assertTrue(newLink.await())
        capture(6_000)
        repeat(8) {
            second.caption("다시!", (1000 + it * 600).toString())
            capture(800)
        }
        assertTrue(pipeline.isReady)
        assertEquals(1, draftsCleared)
        pipeline.abort()
    }

    @Test fun terminalErrorRacingWithRejectedAudioIsNotRetriedAsAConnectionLoss() = scope.runTest {
        val link = connected()
        link.failureCode = "quota"
        assertFalse(pipeline.offerPcm(ByteArray(2), 2))
        link.send(CloudCaptionEvent.Error("connection"))
        assertEquals(listOf(cloudErrorMessage("quota")), errors)
        assertFalse(pipeline.awaitReady())
        assertEquals(1, links.size)
    }

    @Test fun rejectedTicketStopsBeforeAudioWithoutRequestingPlay() = scope.runTest {
        val start = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        links.single().send(CloudCaptionEvent.Error("auth"))
        assertFalse(start.await())
        assertFalse(pipeline.isReady)
        assertFalse(pipeline.offerPcm(ByteArray(1280), 1280))
        assertFalse(errors.single().contains("Google Play"))
        assertTrue(errors.single().contains("OA-01"))
        assertFalse(pipeline.awaitReady())
        assertEquals(1, links.size)
    }

    @Test fun onlyTransientErrorsCanRetryEvenWhenTheCallerResumes() = scope.runTest {
        for (code in listOf("auth", "quota", "config", "upstream", "unknown")) {
            val isolated = CloudSpeechPipeline(
                createSession = { _, _, callback -> Link(callback).also { links += it } },
                task = CloudCaptionTask.TRANSCRIBE, language = "ja", nextId = { ++lineId },
                publish = { _, _, _ -> }, discardDrafts = {}, onFailure = errors::add
            )
            val start = async(start = CoroutineStart.UNDISPATCHED) { isolated.awaitReady() }
            links.last().send(CloudCaptionEvent.Error(code))
            assertFalse(start.await())
            isolated.resume()
            assertFalse(isolated.awaitReady())
            assertEquals(cloudErrorMessage(code), errors.last())
            assertFalse(errors.last().contains("API"))
        }
        assertEquals(5, links.size)
        assertEquals(5, errors.size)
    }

    @Test fun retryDelayIncreasesAndCapsEvenWithRapidReadyDisconnectCycles() = scope.runTest {
        connected().send(CloudCaptionEvent.Error("server"))
        for ((attempt, delay) in listOf(500L, 1_000L, 2_000L, 5_000L, 10_000L, 20_000L, 30_000L, 30_000L).withIndex()) {
            val reconnect = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
            testScheduler.advanceTimeBy(delay)
            assertEquals(attempt + 1, links.size)
            testScheduler.runCurrent()
            assertEquals(attempt + 2, links.size)
            links.last().send(CloudCaptionEvent.Ready)
            assertTrue(reconnect.await())
            links.last().send(CloudCaptionEvent.Closed)
        }
        assertTrue(errors.isEmpty())
        pipeline.abort()
    }

    @Test fun aStableSessionResetsTheRetryDelayForAnUnrelatedFailure() = scope.runTest {
        connected().send(CloudCaptionEvent.Closed)
        repeat(4) {
            val reconnect = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
            testScheduler.advanceTimeBy(500)
            testScheduler.runCurrent()
            links.last().send(CloudCaptionEvent.Ready)
            assertTrue(reconnect.await())
            testScheduler.advanceTimeBy(30_000)
            links.last().send(CloudCaptionEvent.Closed)
        }
        assertTrue(errors.isEmpty())
        assertEquals(5, links.size)
        pipeline.abort()
    }

    @Test fun aLongOutageStillAllowsTimeForTheHandshake() = scope.runTest {
        connected().send(CloudCaptionEvent.Error("connection"))
        val notices = mutableListOf<String>()
        var online = false
        val reconnect = async(start = CoroutineStart.UNDISPATCHED) {
            pipeline.awaitReady(networkAvailable = { online }, onRecovering = notices::add)
        }
        testScheduler.advanceTimeBy(60_000)
        assertEquals(1, links.size)
        assertEquals(listOf("연결 복구 중"), notices)
        online = true
        testScheduler.advanceTimeBy(3_000)
        assertEquals(2, links.size)
        assertTrue(errors.isEmpty())
        links.last().send(CloudCaptionEvent.Ready)
        assertTrue(reconnect.await())
        assertTrue(pipeline.offerPcm(ByteArray(640), 640))
        pipeline.abort()
    }

    @Test fun firstVideoAndMicLinesSurviveHandoverAndPauseWithoutReplayingTheOldStream() = scope.runTest {
        var live = connected()
        val expected = mutableListOf<String>()
        for (source in listOf(AudioSource.SYSTEM, AudioSource.MIC)) {
            for (pause in listOf(false, true)) {
                val stale = live
                if (pause) pipeline.pause() else pipeline.networkChanged()
                assertTrue(stale.aborted)
                assertFalse(pipeline.offerPcm(ByteArray(640), 640))
                if (pause) pipeline.resume()
                val ready = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
                if (!pause) testScheduler.advanceTimeBy(501)
                live = links.last()
                assertNotSame(stale, live)
                live.send(CloudCaptionEvent.Ready)
                assertTrue(ready.await())
                val length = pipeline.captureBytes(source)
                assertEquals(if (source == AudioSource.SYSTEM) 642 else 1282, length)
                assertTrue(pipeline.offerPcm(ByteArray(length) { 7 }, length))
                val first = "첫 대사 ${expected.size + 1}!"
                stale.send(CloudCaptionEvent.Delta("지난 연결!", null))
                live.send(CloudCaptionEvent.Delta(first, null))
                expected += first
                assertEquals(expected, messages)
                assertEquals(1, live.frames)
            }
        }
        assertTrue(errors.isEmpty())
        pipeline.abort()
    }

    @Test fun passiveNetworkHandoverCancelsOnlyTheCurrentLinkAndWaitsForInternet() = scope.runTest {
        val old = connected()
        pipeline.networkChanged()
        assertTrue(old.aborted)
        assertFalse(pipeline.isReady)
        var online = false
        val ready = async { pipeline.awaitReady(networkAvailable = { online }) }
        testScheduler.advanceTimeBy(1500)
        assertEquals(1, links.size)
        online = true
        testScheduler.advanceTimeBy(251)
        assertEquals(2, links.size)
        links.last().send(CloudCaptionEvent.Ready)
        assertTrue(ready.await())
        pipeline.pause()
        pipeline.networkChanged()
        assertFalse(pipeline.awaitReady())
        assertEquals(2, links.size)
        assertTrue(errors.isEmpty())
    }

    @Test fun networkHandoverCancelsAStaleHandshakeAndCaptionsResumeAfterTheNewLinkIsReady() = scope.runTest {
        val original = connected()
        original.send(CloudCaptionEvent.Error("connection"))
        var online = true
        val reconnect = async(start = CoroutineStart.UNDISPATCHED) {
            pipeline.awaitReady(networkAvailable = { online })
        }
        testScheduler.advanceTimeBy(501)
        assertEquals(2, links.size)
        val stale = links.last()
        val audio = ByteArray(640)
        assertFalse(pipeline.offerPcm(audio, audio.size))

        online = false
        pipeline.networkChanged()
        assertTrue(stale.aborted)
        stale.failureCode = "auth"
        stale.send(CloudCaptionEvent.Error("auth"))
        stale.send(CloudCaptionEvent.Ready)
        stale.send(CloudCaptionEvent.Delta("이전 연결의 자막", null))
        testScheduler.advanceTimeBy(2_000)
        assertEquals(2, links.size)
        assertTrue(reconnect.isActive)
        assertTrue(errors.isEmpty())
        assertTrue(messages.isEmpty())

        online = true
        testScheduler.advanceTimeBy(251)
        assertEquals(3, links.size)
        val current = links.last()
        assertFalse(pipeline.offerPcm(audio, audio.size))
        current.send(CloudCaptionEvent.Ready)
        assertTrue(reconnect.await())
        assertTrue(pipeline.offerPcm(audio, audio.size))
        current.send(CloudCaptionEvent.Delta("새 연결의 자막!", null))

        assertEquals(0, original.frames)
        assertEquals(0, stale.frames)
        assertEquals(1, current.frames)
        assertEquals(listOf("새 연결의 자막!"), messages)
        assertTrue(errors.isEmpty())
        pipeline.abort()
    }

    @Test fun startingOfflineWaitsForConnectivityWithoutRequestingCredentials() = scope.runTest {
        var online = false
        val start = async { pipeline.awaitReady(networkAvailable = { online }) }
        testScheduler.advanceTimeBy(60_000)
        assertTrue(links.isEmpty())
        assertTrue(start.isActive)
        online = true
        testScheduler.advanceTimeBy(251)
        links.single().send(CloudCaptionEvent.Ready)
        assertTrue(start.await())
        assertTrue(errors.isEmpty())
        pipeline.abort()
    }

    @Test fun pauseCancelsAnExtendedOfflineWaitAndResumeUsesAFreshLink() = scope.runTest {
        connected().send(CloudCaptionEvent.Closed)
        val reconnect = async { pipeline.awaitReady(networkAvailable = { false }) }
        testScheduler.advanceTimeBy(60_000)
        assertTrue(reconnect.isActive)
        pipeline.pause()
        assertFalse(reconnect.await())
        assertEquals(1, links.size)
        assertTrue(errors.isEmpty())
        pipeline.resume()
        connected()
        assertEquals(2, links.size)
        pipeline.abort()
    }

    @Test fun pauseDuringBackoffInvalidatesThatAttemptEvenIfResumedBeforeItWakes() = scope.runTest {
        connected().send(CloudCaptionEvent.Closed)
        val reconnect = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        pipeline.pause()
        pipeline.resume()
        assertFalse(reconnect.await())
        assertEquals(1, links.size)
        assertEquals(0L, testScheduler.currentTime)
        connected()
        assertEquals(2, links.size)
        assertTrue(errors.isEmpty())
    }

    @Test fun stopDuringBackoffCancelsFurtherRequestsAndDoesNotReportAFailedDrain() = scope.runTest {
        connected().send(CloudCaptionEvent.Error("connection"))
        val reconnect = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        pipeline.endInput()
        assertFalse(reconnect.await())
        assertTrue(pipeline.finish())
        pipeline.resume()
        assertFalse(pipeline.awaitReady())
        assertEquals(1, links.size)
        assertTrue(errors.isEmpty())
    }

    @Test fun revokingCapturePermissionBeforeTheRetryStopsWithoutReopeningTheSocket() = scope.runTest {
        connected().send(CloudCaptionEvent.Error("connection"))
        var allowed = true
        val reconnect = async(start = CoroutineStart.UNDISPATCHED) {
            pipeline.awaitReady(captureAllowed = { allowed })
        }
        allowed = false
        assertFalse(reconnect.await())
        assertEquals(1, links.size)
        assertTrue(errors.single().contains("권한"))
        pipeline.resume()
        assertFalse(pipeline.awaitReady())
    }

    @Test fun revokingPermissionDuringAHandshakeBlocksReadinessAndLateCallbacks() = scope.runTest {
        connected().send(CloudCaptionEvent.Closed)
        var allowed = true
        val retry = async(start = CoroutineStart.UNDISPATCHED) {
            pipeline.awaitReady(captureAllowed = { allowed })
        }
        testScheduler.advanceTimeBy(500)
        testScheduler.runCurrent()
        allowed = false
        links.last().send(CloudCaptionEvent.Ready)
        links.last().send(CloudCaptionEvent.Delta("늦음!", null))
        assertFalse(retry.await())
        assertTrue(links.last().aborted)
        assertFalse(pipeline.offerPcm(ByteArray(2), 2))
        assertTrue(messages.isEmpty())
        assertTrue(errors.single().contains("권한"))
    }

    @Test fun handshakeFailuresBackOffAndAnUnresponsiveSocketIsReplaced() = scope.runTest {
        val notices = mutableListOf<String>()
        val start = async(start = CoroutineStart.UNDISPATCHED) {
            pipeline.awaitReady(onRecovering = notices::add)
        }
        links.single().send(CloudCaptionEvent.Error("server"))
        for (delay in listOf(500L, 1_000L, 2_000L)) {
            testScheduler.advanceTimeBy(delay)
            testScheduler.runCurrent()
            links.last().send(CloudCaptionEvent.Error("connection"))
        }
        testScheduler.advanceTimeBy(5_001)
        assertEquals(5, links.size)
        val stalled = links.last()
        testScheduler.advanceTimeBy(RELAY_STARTUP_TIMEOUT_MS + 11_001)
        assertTrue(stalled.aborted)
        assertEquals(6, links.size)
        stalled.send(CloudCaptionEvent.Ready)
        assertFalse(pipeline.isReady)
        links.last().send(CloudCaptionEvent.Ready)
        assertTrue(start.await())
        assertEquals(listOf("연결 복구 중"), notices)
        assertTrue(errors.isEmpty())
        pipeline.abort()
    }

    @Test fun quietFirstSignalStartsOneDeadlineAndOnlyTextClearsIt() = scope.runTest {
        val link = connected()
        capture(12_000, silent = true)
        val quiet = ByteArray(640) { if (it % 2 == 0) 239.toByte() else 0 }
        fun send() = assertTrue(pipeline.offerPcm(quiet, quiet.size))
        send()
        repeat(399) { testScheduler.advanceTimeBy(20); send() }
        link.send(CloudCaptionEvent.Delta(" ", null))
        assertTrue(stalls.isEmpty())
        testScheduler.advanceTimeBy(20)
        send()
        assertEquals(listOf(true), stalls)
        capture(22_000)
        assertEquals(listOf(true), stalls)
        assertFalse(link.aborted)
        link.caption("작은 목소리!", "null")
        assertEquals(listOf(true, false), stalls)
        assertFalse(pipeline.retryIfDelayed())
        pipeline.abort()
    }

    @Test fun shortGapsDoNotRestartFirstCaptionWaitAndManualRetryDropsTheOldLink() = scope.runTest {
        val link = connected()
        val originalId = requireNotNull(pipeline.readyConnectionId)
        repeat(3) { capture(1_000); capture(2_000, silent = true) }
        assertEquals(listOf(true), stalls)
        assertFalse(link.aborted)
        assertTrue(pipeline.retryIfDelayed())
        assertFalse(pipeline.retryIfDelayed())
        assertNull(pipeline.readyConnectionId)
        val fresh = connected()
        assertNotEquals(originalId, requireNotNull(pipeline.readyConnectionId))
        assertEquals(0, fresh.frames)
        link.send(CloudCaptionEvent.Error("no_caption"))
        capture(8_020)
        link.caption("이전 연결!", "null")
        assertEquals(listOf(true, false, true), stalls)
        fresh.caption("현재 연결!", "null")
        assertEquals(listOf(true, false, true, false), stalls)
        assertEquals(listOf("현재 연결!"), messages)
        pipeline.abort()
    }

    @Test fun longSilenceAfterBriefNoiseNeverAsksForReconnect() = scope.runTest {
        connected()
        capture(1_000)
        capture(12_000, silent = true)
        assertTrue(stalls.isEmpty())
        assertFalse(pipeline.retryIfDelayed())
        capture(1_000)
        assertTrue(stalls.isEmpty())
        pipeline.abort()
    }

    @Test fun aLongResponseGapWarnsOnlyForSustainedSignalAndNeverRestartsAutomatically() = scope.runTest {
        val link = connected()
        link.caption("첫 문장!", "null")
        capture(22_000, silent = true)
        repeat(8) {
            capture(200)
            capture(2_200, silent = true)
        }
        capture(19_800)
        assertTrue(stalls.isEmpty())
        assertFalse(pipeline.retryIfDelayed())
        capture(4_200)
        assertEquals(listOf(true), stalls)
        assertTrue(pipeline.isReady)
        assertFalse(link.aborted)
        link.caption("늦은 도착!", "null")
        assertEquals(listOf(true, false), stalls)
        assertFalse(pipeline.retryIfDelayed())
        capture(20_000)
        capture(3_000, silent = true)
        assertEquals(listOf(true, false, true, false), stalls)
        assertEquals(1, links.size)
        pipeline.abort()
    }

    @Test fun transcriptionNoticesWaitForTextAndIgnoreCommitAcknowledgements() = scope.runTest {
        val transcription = CloudSpeechPipeline(
            createSession = { _, _, send -> Link(send).also { links += it } },
            task = CloudCaptionTask.TRANSCRIBE, language = "auto", nextId = { ++lineId },
            publish = { _, _, _ -> }, discardDrafts = {}, onFailure = errors::add,
            onResponseStall = stalls::add, nowMs = { testScheduler.currentTime }
        )
        val start = async(start = CoroutineStart.UNDISPATCHED) { transcription.awaitReady() }
        val link = links.single()
        link.send(CloudCaptionEvent.Ready)
        assertTrue(start.await())
        val samples = ByteArray(3200) { 4 }
        repeat(200) { assertTrue(transcription.offerPcm(samples, samples.size)) }
        link.send(CloudCaptionEvent.Committed("1"))
        link.send(CloudCaptionEvent.Delta(" ", "1"))
        assertEquals(listOf(true), stalls)
        link.send(CloudCaptionEvent.Final("여기 있어요.", "1"))
        assertEquals(listOf(true, false), stalls)
        assertFalse(transcription.retryIfDelayed())
        assertTrue(transcription.finish())
    }

    @Test fun manualReconnectRequiresCurrentDelayAndPermissionAndNeverReplaysAudio() = scope.runTest {
        var allowed = true
        val start = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady(captureAllowed = { allowed }) }
        val old = links.single()
        old.send(CloudCaptionEvent.Ready)
        assertTrue(start.await())
        capture(20_000)
        allowed = false
        assertFalse(pipeline.retryIfDelayed())
        allowed = true
        assertTrue(pipeline.retryIfDelayed())
        assertFalse(pipeline.retryIfDelayed())
        assertTrue(old.aborted)
        assertEquals(listOf(true, false), stalls)
        assertFalse(pipeline.offerPcm(ByteArray(640), 640))
        val fresh = connected()
        assertEquals(0, fresh.frames)
        old.caption("오래된 문장!", "null")
        fresh.caption("첫 자막!", "null")
        assertEquals(listOf("첫 자막!"), messages)
        capture(20_000)
        pipeline.pause()
        assertFalse(pipeline.retryIfDelayed())
        pipeline.resume()
        assertFalse(pipeline.retryIfDelayed())
        connected()
        capture(20_000)
        pipeline.endInput()
        assertFalse(pipeline.retryIfDelayed())
        assertTrue(pipeline.finish())
        assertTrue(errors.isEmpty())
    }

    @Test fun scheduledRotationKeepsOnlyCompleteKoreanSentencesWithoutReplayingAudio() = scope.runTest {
        val first = connected()
        first.caption("도착했습니다.", "0")
        assertTrue(finalized.isEmpty())
        testScheduler.advanceTimeBy(1_800_000)
        first.send(CloudCaptionEvent.Error("renew"))
        assertEquals(listOf(1L to "도착했습니다."), finalized)
        first.caption("늦은 응답!", "0")
        val second = connected()
        assertEquals(0, second.frames)
        second.caption("출발합니다!가격은 3.", "0")
        testScheduler.advanceTimeBy(1_800_000)
        second.send(CloudCaptionEvent.Error("renew"))
        val third = connected()
        third.caption("아직 미완성", "0")
        third.send(CloudCaptionEvent.Error("renew"))
        assertEquals(listOf(1L to "도착했습니다.", 2L to "출발합니다!"), finalized)
        pipeline.abort()
    }

    @Test fun scheduledRotationStartsImmediatelyAndOnlyFailuresConsumeBackoff() = scope.runTest {
        val old = connected()
        testScheduler.advanceTimeBy(1_800_000)
        old.send(CloudCaptionEvent.Error("renew"))
        val ready = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        assertTrue(old.aborted)
        assertEquals(2, links.size)
        assertFalse(pipeline.offerPcm(ByteArray(640), 640))
        links.last().send(CloudCaptionEvent.Error("server"))
        testScheduler.advanceTimeBy(500)
        assertEquals(2, links.size)
        testScheduler.runCurrent()
        assertEquals(3, links.size)
        links.last().send(CloudCaptionEvent.Ready)
        assertTrue(ready.await())
        assertTrue(errors.isEmpty())
        pipeline.abort()
    }

    @Test fun localRotationOpensAFreshSessionButProviderQuotaNeverRenews() = scope.runTest {
        connected().send(CloudCaptionEvent.Error("renew"))
        val reconnect = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        testScheduler.advanceTimeBy(500)
        testScheduler.runCurrent()
        assertEquals(2, links.size)
        links.last().send(CloudCaptionEvent.Ready)
        assertTrue(reconnect.await())
        links.last().send(CloudCaptionEvent.Error("quota"))
        assertFalse(pipeline.awaitReady())
        assertEquals(listOf(cloudErrorMessage("quota")), errors)
        assertEquals(2, links.size)
    }
}
