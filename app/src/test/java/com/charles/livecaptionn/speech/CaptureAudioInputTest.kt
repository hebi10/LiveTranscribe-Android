package com.charles.livecaptionn.speech

import com.charles.livecaptionn.cloud.CloudCaptionSession
import com.charles.livecaptionn.cloud.CloudCaptionTask
import com.charles.livecaptionn.cloud.OpenAiRealtimeProtocol
import com.charles.livecaptionn.settings.AudioSource
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CaptureAudioInputTest {
    private class Recorder(
        private val scope: TestScope,
        source: AudioSource = AudioSource.SYSTEM,
        task: CloudCaptionTask = CloudCaptionTask.TRANSLATE,
        metered: Boolean = false,
        language: String = "auto"
    ) {
        var online = true
        var allowed = true
        var live: Byte = 9
        val pending = ArrayDeque<ByteArray>()
        val accepted = ByteArrayOutputStream()
        var wireBytes = 0
        val commands = mutableListOf<String>()
        val failures = mutableListOf<String>()
        lateinit var ready: () -> Unit
        val cloud = CloudSpeechPipeline(
            createSession = { mode, hint, callback ->
                val protocol = OpenAiRealtimeProtocol(mode, hint)
                ready = { protocol.receive("""{"type":"session.updated"}""").events.forEach(callback) }
                object : CloudCaptionSession {
                    override fun start() = true
                    override fun abort() {}
                    override suspend fun finish() = true
                    override fun offerPcm(bytes: ByteArray, length: Int): Boolean {
                        val batch = protocol.offerPcm(bytes, length)
                        batch.events.forEach(callback)
                        wireBytes += batch.outbound.sumOf { it.length }
                        commands += batch.outbound.map { JSONObject(it).getString("type") }
                        accepted.write(bytes, 0, length)
                        return true
                    }
                }
            },
            task = task, language = language, nextId = { 1L }, publish = { _, _, _ -> },
            playback = source == AudioSource.SYSTEM, metered = metered,
            discardDrafts = {}, onFailure = failures::add, nowMs = { scope.testScheduler.currentTime }
        )
        val buffer = ByteArray(3200)
        val input = CaptureAudioInput(
            buffer, scope.coroutineContext, source, cloud, metered,
            readAvailable = { bytes -> pending.removeFirstOrNull()?.let { it.copyInto(bytes); it.size } ?: 0 },
            readLive = { bytes, size -> bytes.fill(live, 0, size); size }
        )

        fun opening() = scope.async(start = CoroutineStart.UNDISPATCHED) {
            input.awaitReady({ online }, { allowed }, {})
        }

        fun capture(now: Long = 0): Boolean {
            val n = input.read()
            return input.decision(n, now) == AudioDecision.SEND && cloud.offerPcm(buffer, n)
        }
    }

    @Test fun firstVideoSamplesArrivingDuringSetupAreSentOnceAfterSessionUpdated() = runTest {
        val recorder = Recorder(this, metered = true)
        val start = recorder.opening()
        val first = ByteArray(642).also { it[0] = 1 } // a single very quiet sample
        recorder.pending.add(first)
        testScheduler.advanceTimeBy(150)
        val second = ByteArray(640) { 4 }
        recorder.pending.add(second)
        assertEquals(0, recorder.accepted.size())
        recorder.ready()
        assertTrue(start.await())
        repeat(3) { assertTrue(recorder.capture()) }
        assertArrayEquals(first + second + ByteArray(640) { 9 }, recorder.accepted.toByteArray())
        recorder.cloud.abort()
    }

    @Test fun slowHandshakeKeepsAtMostTheLast600msOfPlaybackInOrder() = runTest {
        val recorder = Recorder(this, task = CloudCaptionTask.TRANSCRIBE, language = "ja")
        val start = recorder.opening()
        repeat(12) { index ->
            recorder.pending.add(ByteArray(3200) { (index + 1).toByte() })
            testScheduler.advanceTimeBy(100)
        }
        assertEquals(0, recorder.accepted.size())
        recorder.ready()
        assertTrue(start.await())
        repeat(7) { assertTrue(recorder.capture()) }
        val tail = ByteArray(19200) { (7 + it / 3200).toByte() }
        assertArrayEquals(tail + ByteArray(3200) { 9 }, recorder.accepted.toByteArray())
        recorder.cloud.abort()
    }

    @Test fun intermittentReadsDoNotKeepOldSpeechAliveBeyondTheOpeningWindow() = runTest {
        val recorder = Recorder(this)
        val start = recorder.opening()
        recorder.pending.add(ByteArray(642) { 3 })
        testScheduler.advanceTimeBy(450)
        recorder.pending.add(ByteArray(642) { 4 })
        testScheduler.advanceTimeBy(400)
        recorder.ready()
        assertTrue(start.await())
        assertTrue(recorder.capture())
        assertArrayEquals(ByteArray(642) { 4 }, recorder.accepted.toByteArray())
        recorder.cloud.abort()
    }

    @Test fun stoppingOrRevokingPermissionDuringSetupClearsTheReadBufferAndRejectsLateReady() = runTest {
        for (revoke in listOf(true, false)) {
            val recorder = Recorder(this)
            val start = recorder.opening()
            recorder.pending.add(ByteArray(3200) { 3 })
            testScheduler.advanceTimeBy(250)
            assertTrue(recorder.pending.isEmpty())
            if (revoke) recorder.allowed = false else recorder.cloud.endInput()
            testScheduler.advanceTimeBy(200)
            assertTrue(start.isCompleted)
            recorder.ready()
            assertFalse(start.await())
            assertFalse(recorder.cloud.isReady)
            assertArrayEquals(ByteArray(3200), recorder.buffer)
            assertEquals(0, recorder.accepted.size())
            assertEquals(if (revoke) 1 else 0, recorder.failures.size)
        }
    }

    @Test fun aFullVideoOpeningFitsTheUploadBudgetWithoutChangingTheFrameClock() = runTest {
        val recorder = Recorder(this)
        val start = recorder.opening()
        repeat(6) { recorder.pending.add(ByteArray(3200) { -1 }) }
        recorder.ready()
        assertTrue(start.await())
        repeat(30) { assertTrue(recorder.capture()) }
        assertEquals(19_200, recorder.accepted.size())
        assertEquals(30, recorder.commands.size)
        assertTrue(recorder.wireBytes < 64_000)
        // One live lookahead sample completes the third 200 ms window.
        assertTrue(recorder.capture())
        assertEquals(19_202, recorder.accepted.size())
        recorder.cloud.abort()
    }

    @Test fun leadingPlaybackSilenceCannotSplitTheFirstWordAtThe12SecondLimit() = runTest {
        for (language in listOf("auto", "en", "ja")) {
            val recorder = Recorder(this, task = CloudCaptionTask.TRANSCRIBE, language = language)
            val start = recorder.opening()
            recorder.ready()
            assertTrue(start.await())
            recorder.live = 0
            repeat(119) { recorder.capture(it * 100L) }
            recorder.live = 7
            assertTrue(recorder.capture(11_900L))
            assertFalse("input_audio_buffer.commit" in recorder.commands)
            assertEquals(3200, recorder.accepted.size())
            recorder.live = 0
            repeat(6) { assertTrue(recorder.capture(12_000L + it * 100L)) }
            assertEquals(1, recorder.commands.count { it == "input_audio_buffer.commit" })
            recorder.cloud.abort()
        }
    }

    @Test fun permissionRevokedBetweenReadyAndTheFirstSoundPreventsAnUpload() = runTest {
        val recorder = Recorder(this)
        val start = recorder.opening()
        recorder.pending.add(ByteArray(642) { 3 })
        recorder.ready()
        assertTrue(start.await())
        recorder.allowed = false
        assertFalse(recorder.capture())
        assertEquals(0, recorder.accepted.size())
        assertTrue(recorder.failures.single().contains("권한"))
        assertFalse(recorder.cloud.isReady)
    }

    @Test fun microphoneAndInterruptedHandshakesDiscardTheRecorderBacklog() = runTest {
        for (scenario in listOf("mic", "offline", "handover", "pause")) {
            val mic = scenario == "mic"
            val recorder = Recorder(this, source = if (mic) AudioSource.MIC else AudioSource.SYSTEM)
            recorder.online = scenario != "offline"
            var start = recorder.opening()
            recorder.pending.add(ByteArray(1282) { 4 })
            testScheduler.advanceTimeBy(250)
            when (scenario) {
                "pause" -> {
                    recorder.cloud.pause()
                    recorder.cloud.resume()
                    assertFalse(start.await())
                    start = recorder.opening()
                }
                "handover" -> recorder.cloud.networkChanged()
                "offline" -> recorder.online = true
            }
            testScheduler.advanceTimeBy(501)
            recorder.pending.add(ByteArray(642) { 5 })
            recorder.ready()
            assertTrue(start.await())
            assertTrue(recorder.capture())
            assertArrayEquals(scenario, ByteArray(if (mic) 1282 else 642) { 9 }, recorder.accepted.toByteArray())
            recorder.cloud.abort()
        }
    }
}
