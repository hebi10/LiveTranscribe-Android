package com.charles.livecaptionn.cloud

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OpenAiCaptionSessionTest {
    @Test fun onlyExplicitRelayNoCaptionProtectsTheCurrentConnection() {
        for (task in CloudCaptionTask.entries) {
            val diagnostic = CaptionConnectionDiagnostics { 0L }
            val provider = FakeProvider(task = task, diagnostics = diagnostic)
            provider.ready()
            assertTrue(provider.session.offerPcm(ByteArray(3_200) { 5 }))
            provider.message("""{"type":"error","error":{"code":"relay_no_caption"}}""")
            assertEquals(CloudCaptionEvent.Error("no_caption"), provider.events.last())
            assertEquals("no_caption", provider.session.failureCode)
            assertEquals("no_caption", diagnostic.lastFailure?.reason)
            assertFalse(provider.session.offerPcm(ByteArray(3_200)))
        }
    }

    @Test fun repeatedNoCaptionAttemptsHaveAnExplicitTerminalWaitHint() {
        val provider = FakeProvider()
        provider.ready()
        provider.message("""{"type":"error","error":{"code":"relay_audio_wait"}}""")
        assertEquals(CloudCaptionEvent.Error("audio_wait"), provider.events.last())
        assertEquals("audio_wait", provider.session.failureCode)
    }

    @Test fun accountExhaustionIsNotLostDuringTheTicketHandshake() {
        val provider = FakeProvider()
        provider.session.start()
        provider.disconnect(captionHandshakeError(402))
        assertEquals(CloudCaptionEvent.Error("time_exhausted"), provider.events.single())
    }

    @Test fun relayRejectionDoesNotSuggestPlayRepair() {
        val diagnostic = CaptionConnectionDiagnostics { 0L }
        val provider = FakeProvider(diagnostics = diagnostic)
        provider.session.start()
        provider.disconnect("auth")
        assertEquals("auth", provider.session.failureCode)
        assertEquals("auth", diagnostic.lastFailure?.reason)
        val message = com.charles.livecaptionn.speech.cloudErrorMessage("auth")
        assertFalse(message.contains("API 키"))
        assertFalse(message.contains("Play"))
    }

    @Test
    fun firstCaptionStagesStayOnTheCurrentConnectionIncludingOriginalText() {
        var now = 0L
        val diagnostic = CaptionConnectionDiagnostics { now }
        diagnostic.consentGranted()
        now = 20L
        diagnostic.projectionGranted()
        now = 30L
        diagnostic.captureStarted()
        now = 50L
        val provider = FakeProvider(diagnostics = diagnostic, task = CloudCaptionTask.TRANSCRIBE)
        provider.session.start()
        now = 100L
        provider.open()
        now = 160L
        provider.acceptConfiguration()
        now = 250L
        diagnostic.captureRead(3200)
        diagnostic.signalRead()
        now = 260L
        assertTrue(provider.session.offerPcm(ByteArray(3200) { 5 }))
        diagnostic.signalSent()
        repeat(6) { assertTrue(provider.session.offerPcm(ByteArray(3200))) }
        now = 900L
        provider.message("""{"type":"input_audio_buffer.committed","item_id":"x"}""")
        assertEquals(null, diagnostic.onTranslationDrawn)
        now = 1050L
        provider.message("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"x","transcript":"quiet"}""")
        now = 1070L
        val oldDraw = requireNotNull(diagnostic.onTranslationDrawn)
        oldDraw()
        val timing = diagnostic.timing
        assertEquals(30L, timing.consentToCaptureMs)
        assertEquals(10L, timing.projectionToCaptureMs)
        assertEquals(20L, timing.captureToConnectionMs)
        assertEquals(110L, timing.readyMs)
        assertEquals(200L, timing.firstInputMs)
        assertEquals(210L, timing.firstAcceptedMs)
        assertEquals(1_000L, timing.firstResponseMs)
        assertEquals(1_020L, timing.firstDrawMs)
        assertFalse(timing.toString().contains("quiet"))
        provider.session.abort()
        diagnostic.begin()
        oldDraw()
        assertEquals(timing.generation + 1, diagnostic.timing.generation)
        assertEquals(null, diagnostic.timing.firstInputMs)
        assertEquals(null, diagnostic.timing.firstResponseMs)
        assertEquals(null, diagnostic.timing.firstDrawMs)

        // A subsequent microphone session never inherits screen-sharing permission timing.
        now = 2_000L
        diagnostic.consentGranted()
        now += 80L
        diagnostic.captureStarted()
        diagnostic.begin()
        assertEquals(80L, diagnostic.timing.consentToCaptureMs)
        assertEquals(null, diagnostic.timing.projectionToCaptureMs)
    }

    @Test
    fun blankResponseDoesNotStartOrFinishFirstCaptionTiming() {
        var now = 0L
        val diagnostic = CaptionConnectionDiagnostics { now }
        val provider = FakeProvider(diagnostics = diagnostic)
        provider.ready()
        assertTrue(provider.session.offerPcm(ByteArray(1280) { 1 }))
        diagnostic.signalSent()
        now = 125L
        provider.message("""{"type":"session.output_transcript.delta","delta":"  "}""")
        assertEquals(null, diagnostic.onTranslationDrawn)
        assertEquals(null, diagnostic.timing.firstSignalToDeltaMs)
        now = 300L
        provider.message("""{"type":"session.output_transcript.delta","delta":"도착"}""")
        now = 450L
        requireNotNull(diagnostic.onTranslationDrawn).invoke()
        assertEquals(300L, diagnostic.timing.firstSignalToDeltaMs)
        assertEquals(listOf(150L), diagnostic.timing.renderMs)
        provider.session.abort()
    }

    @Test
    fun debugTimingSeparatesConnectionQueueAndDrawAndRejectsStaleFrames() {
        var now = 10_000L
        val diagnostic = CaptionConnectionDiagnostics { now }
        val provider = FakeProvider(diagnostics = diagnostic)
        provider.session.start()
        now += 180
        provider.open()
        now += 120
        provider.acceptConfiguration()
        now += 500
        provider.queuedBytes = 1600
        diagnostic.captureRead(1280)
        now += 5
        assertTrue(provider.session.offerPcm(ByteArray(1280) { 3 }))
        diagnostic.signalSent()
        now += 320
        provider.message("""{"type":"session.output_transcript.delta","delta":"비공개"}""")
        val first = requireNotNull(diagnostic.onTranslationDrawn)
        now += 12
        first()
        first()
        now += 10
        provider.message("""{"type":"session.output_transcript.delta","delta":"두 번째"}""")
        val second = requireNotNull(diagnostic.onTranslationDrawn)
        now += 16
        second()
        val timing = diagnostic.timing
        assertEquals(180L, timing.connectMs)
        assertEquals(120L, timing.configurationMs)
        assertEquals(5L, timing.maxReadToQueueMs)
        assertEquals(1600L, timing.maxQueuedBytes)
        assertEquals(320L, timing.firstSignalToDeltaMs)
        assertEquals(listOf(12L, 16L), timing.renderMs)
        assertFalse(timing.toString().contains("비공개"))
        provider.message("""{"type":"session.output_transcript.delta","delta":"폐기"}""")
        val stale = requireNotNull(diagnostic.onTranslationDrawn)
        provider.session.abort()
        stale()
        assertEquals(timing, diagnostic.timing)
        diagnostic.begin()
        stale()
        assertTrue(diagnostic.timing.renderMs.isEmpty())
        assertEquals(null, diagnostic.timing.firstSignalToDeltaMs)
    }

    @Test
    fun onlyVisibleUpdatesAreCountedAndTheDebugWindowIsBounded() {
        var now = 0L
        val diagnostic = CaptionConnectionDiagnostics { now }
        val provider = FakeProvider(diagnostics = diagnostic)
        provider.ready()
        fun next(): () -> Unit {
            provider.message("""{"type":"session.output_transcript.delta","delta":"조각"}""")
            return requireNotNull(diagnostic.onTranslationDrawn)
        }
        val superseded = next()
        val rendered = next()
        superseded()
        now += 20
        rendered()
        assertEquals(listOf(20L), diagnostic.timing.renderMs)
        repeat(256) {
            val draw = next()
            now += 8
            draw()
        }
        assertEquals(List(256) { 8L }, diagnostic.timing.renderMs)
        assertEquals(null, diagnostic.timing.firstSignalToDeltaMs)
        provider.session.abort()
    }

    @Test
    fun audioIsSentOnlyAfterSessionConfigurationIsAcknowledged() {
        val provider = FakeProvider()
        assertTrue(provider.session.start())
        assertFalse(provider.session.offerPcm(ByteArray(3_200)))
        provider.open()
        assertFalse(provider.session.offerPcm(ByteArray(3_200)))
        provider.acceptConfiguration()
        assertTrue(provider.session.offerPcm(ByteArray(3_200)))

        assertEquals(listOf("session.update", "session.input_audio_buffer.append"), provider.messageTypes())
        assertEquals(listOf(CloudCaptionEvent.Ready), provider.events)
        provider.session.abort()
    }

    @Test
    fun finishingShutsOffInputAndDeliversProviderTailBeforeClosed() = runTest {
        val provider = FakeProvider()
        provider.ready()
        assertTrue(provider.session.offerPcm(ByteArray(3_200)))
        val finished = async(start = CoroutineStart.UNDISPATCHED) { provider.session.finish() }
        assertFalse(provider.session.offerPcm(ByteArray(3_200)))
        assertEquals("session.close", provider.messageTypes().last())
        provider.message("""{"type":"session.output_transcript.delta","delta":"끝"}""")
        provider.message("""{"type":"session.closed"}""")

        assertTrue(finished.await())
        assertTrue(provider.closed)
        assertEquals(listOf(CloudCaptionEvent.Ready, CloudCaptionEvent.Delta("끝", null), CloudCaptionEvent.Closed),
            provider.events)
    }

    @Test
    fun aBackedUpSocketIsCanceledAndLateEventsAreIgnored() {
        val provider = FakeProvider()
        provider.ready()
        // A 100 ms silent translation frame is 6,400 base64 bytes plus 55 JSON bytes.
        provider.queuedBytes = 57_546L
        assertFalse(provider.session.offerPcm(ByteArray(3_200)))
        provider.disconnect("connection")
        provider.message("""{"type":"session.output_transcript.delta","delta":"늦은 자막"}""")
        assertTrue(provider.canceled)
        assertEquals(listOf("session.update"), provider.messageTypes())
        assertEquals(listOf(CloudCaptionEvent.Ready, CloudCaptionEvent.Error("backpressure")), provider.events)
    }

    @Test
    fun socketAllowsAnExactFitButRejectsAnOverflowingQueue() {
        val provider = FakeProvider()
        provider.ready()
        provider.queuedBytes = 57_545L
        assertTrue(provider.session.offerPcm(ByteArray(3_200)))
        provider.queuedBytes = Long.MAX_VALUE
        assertFalse(provider.session.offerPcm(ByteArray(3_200)))
        assertEquals(listOf("session.update", "session.input_audio_buffer.append"), provider.messageTypes())
        assertEquals(CloudCaptionEvent.Error("backpressure"), provider.events.last())
    }

    @Test
    fun invalidConnectionConfigurationCannotTriggerAnAutomaticRetry() {
        val events = mutableListOf<CloudCaptionEvent>()
        val session = OpenAiCaptionSession(CloudCaptionTask.TRANSCRIBE, "auto",
            connect = { throw IllegalArgumentException() }, onEvent = events::add)
        assertFalse(session.start())
        assertEquals(listOf(CloudCaptionEvent.Error("config")), events)
    }

    @Test
    fun firstClassifiedFailureSurvivesLateSocketShutdown() {
        for (code in listOf("server", "connection", "backpressure", "auth", "quota", "busy", "config", "upstream")) {
            val provider = FakeProvider()
            provider.ready()
            provider.disconnect(code)
            provider.disconnect("connection")
            assertFalse(provider.session.offerPcm(ByteArray(3_200)))
            assertEquals(code, provider.session.failureCode)
            assertEquals(listOf(CloudCaptionEvent.Ready, CloudCaptionEvent.Error(code)), provider.events)
        }
    }

    @Test
    fun finalDrainDoesNotRenewWhenTheLocalSessionTimerElapses() = runTest {
        val provider = FakeProvider(StandardTestDispatcher(testScheduler))
        provider.ready()
        testScheduler.advanceTimeBy(1_799_900)
        val finished = async(start = CoroutineStart.UNDISPATCHED) { provider.session.finish() }
        testScheduler.advanceTimeBy(150)
        provider.message("""{"type":"session.closed"}""")
        assertTrue(finished.await())
        assertEquals(listOf(CloudCaptionEvent.Ready, CloudCaptionEvent.Closed), provider.events)
    }

    @Test
    fun diagnosticsFreezeFirstReasonAndNumericTimingsWithoutProviderContent() {
        var now = 5_000L
        val diagnostic = CaptionConnectionDiagnostics { now }
        val provider = FakeProvider(diagnostics = diagnostic)
        provider.ready()
        diagnostic.captureRead(3200)
        now += 100
        provider.session.offerPcm(ByteArray(3200))
        now += 30
        provider.message("""{"type":"session.output_transcript.delta","delta":"private"}""")
        now += 20
        provider.disconnect("server")
        val result = requireNotNull(diagnostic.lastFailure)
        assertEquals("server", result.reason)
        assertEquals(150L, result.elapsedMs)
        assertEquals(50L, result.sendGapMs)
        assertEquals(20L, result.receiveGapMs)
        assertEquals(3200, result.captureRead)
        assertFalse(result.toString().contains("private"))
        provider.disconnect("connection")
        assertEquals(result, diagnostic.lastFailure)
    }

    @Test
    fun abortWaitsForNeitherProviderAcknowledgmentNorFinalCaptions() = runTest {
        val provider = FakeProvider()
        provider.ready()
        provider.session.abort()
        provider.message("""{"type":"session.closed"}""")
        assertFalse(provider.session.offerPcm(ByteArray(3_200)))
        assertFalse(provider.session.finish())
        assertTrue(provider.canceled)
        assertEquals(listOf("session.update"), provider.messageTypes())
        assertEquals(listOf(CloudCaptionEvent.Ready), provider.events)
    }

    @Test
    fun translationWaitsForTheLastDeltaAfterPlaybackStopsButRejectsNewAudio() = runTest {
        val provider = FakeProvider(StandardTestDispatcher(testScheduler))
        provider.ready()
        assertTrue(provider.session.offerPcm(ByteArray(3_200) { 2 }))
        val done = async(start = CoroutineStart.UNDISPATCHED) { provider.session.finish() }
        testScheduler.advanceTimeBy(7_300)
        assertFalse(done.isCompleted)
        assertFalse(provider.session.offerPcm(ByteArray(3_200)))
        provider.message("""{"type":"session.output_transcript.delta","delta":"끝."}""")
        provider.message("""{"type":"session.closed"}""")
        assertTrue(done.await())
        assertTrue(provider.events.any { it is CloudCaptionEvent.Delta && it.text == "끝." })
        assertEquals(CloudCaptionEvent.Closed, provider.events.last())
    }

    @Test
    fun completedPlaybackStillFailsWhenTheServerNeverConfirmsClose() = runTest {
        val provider = FakeProvider(StandardTestDispatcher(testScheduler))
        provider.ready()
        assertTrue(provider.session.offerPcm(ByteArray(3_200) { 2 }))
        assertFalse(provider.session.finish())
        assertEquals(10_000L, testScheduler.currentTime)
        assertTrue(provider.canceled)
    }

    @Test
    fun finishTimeoutCancelsWithoutACompletedResult() = runTest {
        val provider = FakeProvider(StandardTestDispatcher(testScheduler))
        provider.ready()

        assertFalse(provider.session.finish())
        assertEquals(4_000L, testScheduler.currentTime)
        assertTrue(provider.canceled)
        assertFalse(provider.closed)
        assertEquals(listOf(CloudCaptionEvent.Ready, CloudCaptionEvent.Error("connection")), provider.events)
    }

    @Test
    fun localDurationBoundaryRequestsSessionRenewalWithoutInventingAQuotaError() = runTest {
        val provider = FakeProvider(StandardTestDispatcher(testScheduler))
        provider.ready()
        testScheduler.advanceTimeBy(1_800_000)
        assertEquals(listOf(CloudCaptionEvent.Ready), provider.events)
        testScheduler.runCurrent()
        assertEquals(CloudCaptionEvent.Error("renew"), provider.events.last())
        assertTrue(provider.canceled)
        assertFalse(provider.session.offerPcm(ByteArray(3_200)))
    }

    @Test fun slowTicketDoesNotConsumeTheConfigurationDeadline() = runTest {
        val provider = FakeProvider(StandardTestDispatcher(testScheduler))
        assertTrue(provider.session.start())
        testScheduler.advanceTimeBy(25_000)
        assertFalse(provider.canceled)
        assertFalse(provider.session.offerPcm(ByteArray(3200)))
        provider.open()
        // The relay connects to the provider, sends configuration and waits for an ack.
        testScheduler.advanceTimeBy(17_000)
        provider.acceptConfiguration()
        assertEquals(listOf(CloudCaptionEvent.Ready), provider.events)
        provider.session.abort()
    }

    @Test fun missingConfigurationAfterOpenStillTimesOutPromptly() = runTest {
        val provider = FakeProvider(StandardTestDispatcher(testScheduler))
        assertTrue(provider.session.start())
        testScheduler.advanceTimeBy(15_000)
        provider.open()
        assertFalse(provider.canceled)
        testScheduler.advanceTimeBy(30_001)
        assertTrue(provider.canceled)
        assertEquals(listOf(CloudCaptionEvent.Error("connection")), provider.events)
    }

    @Test fun noSocketUpgradeStillTimesOutWithoutSendingAudio() = runTest {
        val provider = FakeProvider(StandardTestDispatcher(testScheduler))
        assertTrue(provider.session.start())
        testScheduler.advanceTimeBy(43_000)
        assertFalse(provider.canceled)
        testScheduler.runCurrent()
        assertTrue(provider.canceled)
        assertEquals(listOf(CloudCaptionEvent.Error("connection")), provider.events)
        assertTrue(provider.messageTypes().isEmpty())
    }

    private class FakeProvider(
        timerDispatcher: CoroutineDispatcher = Dispatchers.Default,
        diagnostics: CaptionConnectionDiagnostics? = null,
        task: CloudCaptionTask = CloudCaptionTask.TRANSLATE,
    ) : OpenAiSocket {
        private lateinit var listener: OpenAiSocketListener
        private val writes = mutableListOf<String>()
        val events = mutableListOf<CloudCaptionEvent>()
        val session = OpenAiCaptionSession(task, "auto", connect = {
            listener = it
            OpenAiConnection.Connected(this)
        }, onEvent = events::add, timerDispatcher = timerDispatcher, diagnostics = diagnostics)

        override var queuedBytes = 0L
        var canceled = false
        var closed = false

        fun message(text: String) = listener.onMessage(text)
        fun disconnect(code: String) = listener.onDisconnected(code)
        fun open() = listener.onOpen()
        fun acceptConfiguration() = message("""{"type":"session.updated"}""")
        fun ready() {
            session.start()
            open()
            acceptConfiguration()
        }
        fun messageTypes(): List<String> = writes.map { JSONObject(it).getString("type") }
        override fun send(text: String): Boolean = writes.add(text)
        override fun close() { closed = true }
        override fun cancel() { canceled = true }
    }
}
