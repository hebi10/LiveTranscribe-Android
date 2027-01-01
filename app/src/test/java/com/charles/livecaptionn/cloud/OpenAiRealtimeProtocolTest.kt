package com.charles.livecaptionn.cloud

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiRealtimeProtocolTest {
    @Test
    fun fullNegativeSamplesFitTheSameWireBudgetAsSilence() {
        // Android's JSON encoder can escape every slash in base64. Neither the
        // upload budget nor the decoded audio should depend on those characters.
        for (task in CloudCaptionTask.entries) {
            val sound = ByteArray(1280) { -1 }
            val message = ready(task).offerPcm(sound, sound.size).outbound.single()
            val silence = ready(task).offerPcm(ByteArray(1280), 1280).outbound.single()
            assertEquals(silence.encodeToByteArray().size, message.encodeToByteArray().size)
            val decoded = Base64.getDecoder().decode(JSONObject(message).getString("audio"))
            assertArrayEquals(ByteArray(1918) { -1 }, decoded)
        }
    }

    @Test
    fun configuresDedicatedKoreanTranslationAndTranscriptionSeparately() {
        val translation = OpenAiRealtimeProtocol(CloudCaptionTask.TRANSLATE, "ja")
        val translationAudio = JSONObject(translation.configuration())
            .getJSONObject("session").getJSONObject("audio")
        assertEquals("ko", translationAudio.getJSONObject("output").getString("language"))
        assertFalse(translationAudio.has("input"))

        val speech = OpenAiRealtimeProtocol(CloudCaptionTask.TRANSCRIBE, "ja")
        val asrSession = JSONObject(speech.configuration()).getJSONObject("session")
        assertEquals("transcription", asrSession.getString("type"))
        val input = asrSession.getJSONObject("audio").getJSONObject("input")
        assertEquals(24000, input.getJSONObject("format").getInt("rate"))
        assertEquals("audio/pcm", input.getJSONObject("format").getString("type"))
        assertTrue(input.has("turn_detection") && input.isNull("turn_detection"))
        assertEquals("gpt-live-transcribe", input.getJSONObject("transcription").getString("model"))
        assertEquals("ja", input.getJSONObject("transcription").getString("language"))
        val auto = OpenAiRealtimeProtocol(CloudCaptionTask.TRANSCRIBE, "auto")
        val autoInput = JSONObject(auto.configuration()).getJSONObject("session").getJSONObject("audio")
            .getJSONObject("input").getJSONObject("transcription")
        assertFalse(autoInput.has("language"))
    }

    @Test
    fun translationResamplesAcrossFramesAndDrainsUntilProviderCloses() {
        val protocol = ready(CloudCaptionTask.TRANSLATE)
        val first = protocol.offerPcm(samples(0), 2)
        val second = protocol.offerPcm(samples(300, 600, 900), 6)
        val ending = protocol.finishInput()

        assertEquals(listOf("session.input_audio_buffer.append", "session.close"), ending.types())
        val all = (first.outbound + second.outbound + ending.outbound.take(1)).flatMap { json ->
            val event = JSONObject(json)
            assertEquals("session.input_audio_buffer.append", event.getString("type"))
            Base64.getDecoder().decode(event.getString("audio")).toList()
        }.toByteArray()
        assertArrayEquals(samples(0, 200, 400, 600, 800, 900), all)
        assertEquals(emptyList<CloudCaptionEvent>(), ending.events)
        assertEquals(
            listOf(CloudCaptionEvent.Delta(" 이어지는 자막", null)),
            protocol.receive("""{"type":"session.output_transcript.delta","delta":" 이어지는 자막"}""").events
        )
        assertEquals(emptyList<CloudCaptionEvent>(), protocol.receive("""{"type":"session.output_audio.delta","delta":"AAAA"}""").events)
        assertEquals(listOf(CloudCaptionEvent.Closed), protocol.receive("""{"type":"session.closed"}""").events)
        assertEquals(OpenAiProtocolUpdate(), protocol.finishInput())
    }

    @Test
    fun recognitionWaitsForEveryCommitAndEarlierFinalAfterFinishing() {
        val protocol = ready(CloudCaptionTask.TRANSCRIBE)
        val spoken = ByteArray(6400).apply { fillSpeech(this) }
        val quiet = ByteArray(6400)
        protocol.offerPcm(spoken, spoken.size)
        repeat(2) {
            assertFalse("input_audio_buffer.commit" in protocol.offerPcm(quiet, quiet.size).types())
        }
        assertTrue("input_audio_buffer.commit" in protocol.offerPcm(quiet, quiet.size).types())
        assertEquals(OpenAiProtocolUpdate(events = listOf(CloudCaptionEvent.Committed("first"))),
            protocol.receive(committed("first")))

        val last = samples(1000)
        protocol.offerPcm(last, last.size)
        val ending = protocol.finishInput()
        assertEquals("input_audio_buffer.commit", ending.types().last())
        assertEquals(emptyList<CloudCaptionEvent>(), ending.events)
        val tailPcm = ending.outbound.dropLast(1).sumOf {
            Base64.getDecoder().decode(JSONObject(it).getString("audio")).size
        }
        assertEquals(9598, tailPcm)
        assertEquals(OpenAiProtocolUpdate(events = listOf(CloudCaptionEvent.Committed("tail"))),
            protocol.receive(committed("tail")))
        assertEquals(
            listOf(CloudCaptionEvent.Delta("처", "first")),
            protocol.receive("""{"type":"conversation.item.input_audio_transcription.delta","item_id":"first","delta":"처"}""").events
        )
        assertEquals(
            listOf(CloudCaptionEvent.Final("마지막", "tail")),
            protocol.receive(final("tail", "마지막")).events
        )
        assertEquals(
            listOf(CloudCaptionEvent.Final("처음", "first"), CloudCaptionEvent.Closed),
            protocol.receive(final("first", "처음")).events
        )
    }

    @Test
    fun firstContinuousRecognitionCommitsBeforeTheFirstCaptionWarning() {
        for (amplitude in listOf(239, 500)) {
            val protocol = ready(CloudCaptionTask.TRANSCRIBE)
            val sound = samples(*IntArray(1600) { amplitude })
            val silence = ByteArray(sound.size)
            // One entirely silent 12 s window, then another 3 s of leading silence.
            repeat(150) {
                assertFalse("input_audio_buffer.commit" in protocol.offerPcm(silence, silence.size).types())
            }
            val committedAt = mutableListOf<Int>()
            repeat(170) { tick ->
                if ("input_audio_buffer.commit" in protocol.offerPcm(sound, sound.size).types()) {
                    committedAt += (tick + 1) * 100
                }
            }
            // Only the first turn is shortened. Preserve the later 12 s limit.
            assertEquals("amplitude $amplitude", listOf(5_000, 17_000), committedAt)
        }
    }

    @Test
    fun naturalFirstBoundaryKeepsLaterTurnsLongAndTranslationNeverCommits() {
        val protocol = ready(CloudCaptionTask.TRANSCRIBE)
        val sound = samples(*IntArray(1600) { 500 })
        val silence = ByteArray(sound.size)
        repeat(10) { protocol.offerPcm(sound, sound.size) }
        repeat(5) { protocol.offerPcm(silence, silence.size) }
        assertTrue("input_audio_buffer.commit" in protocol.offerPcm(silence, silence.size).types())
        val translation = ready(CloudCaptionTask.TRANSLATE)
        repeat(119) {
            assertFalse("input_audio_buffer.commit" in protocol.offerPcm(sound, sound.size).types())
            assertEquals(listOf("session.input_audio_buffer.append"), translation.offerPcm(sound, sound.size).types())
        }
        assertTrue("input_audio_buffer.commit" in protocol.offerPcm(sound, sound.size).types())
    }

    @Test
    fun quietRecognitionCommitsOnceInTheSilentTailBeforeAutomaticPause() {
        for (amplitude in listOf(239, 240, 241)) {
            val protocol = ready(CloudCaptionTask.TRANSCRIBE)
            val audio = com.charles.livecaptionn.speech.MeteredAudio()
            val sound = ByteArray(3200) { if (it % 2 == 0) amplitude.toByte() else 0 }
            val silence = ByteArray(3200)
            var commits = 0
            repeat(111) { tick ->
                val bytes = if (tick < 10) sound else silence
                val decision = audio.read(bytes, bytes.size, tick * 100L)
                if (tick == 110) {
                    assertEquals(com.charles.livecaptionn.speech.AudioDecision.PAUSE, decision)
                } else {
                    assertEquals(com.charles.livecaptionn.speech.AudioDecision.SEND, decision)
                    commits += protocol.offerPcm(bytes, bytes.size).types().count { it == "input_audio_buffer.commit" }
                }
            }
            assertEquals("amplitude $amplitude", 1, commits)
        }
    }

    @Test
    fun quietContinuousNoiseDoesNotTriggerFrequentRecognitionCommits() {
        val protocol = ready(CloudCaptionTask.TRANSCRIBE)
        val noise = ByteArray(3200) { if (it % 2 == 0) 70 else 0 }
        repeat(96) {
            val bytes = if (it % 5 == 0) noise else ByteArray(3200)
            assertFalse("input_audio_buffer.commit" in protocol.offerPcm(bytes, bytes.size).types())
        }
    }

    @Test
    fun protectedSilenceNeverCommitsARecognitionSegment() {
        val protocol = ready(CloudCaptionTask.TRANSCRIBE)
        val quiet = ByteArray(6400)
        repeat(59) {
            assertFalse("input_audio_buffer.commit" in protocol.offerPcm(quiet, quiet.size).types())
        }
        assertTrue("input_audio_buffer.clear" in protocol.offerPcm(quiet, quiet.size).types())
        protocol.offerPcm(quiet, quiet.size)
        val ending = protocol.finishInput()
        assertTrue(ending.outbound.isEmpty())
        assertEquals(listOf(CloudCaptionEvent.Closed), ending.events)
    }

    @Test
    fun multipleSilentWindowsStillAllowRecognitionInTheSameSession() {
        val protocol = ready(CloudCaptionTask.TRANSCRIBE)
        val quiet = ByteArray(6400)
        val speech = ByteArray(6400).also(::fillSpeech)
        repeat(2) { index ->
            repeat(300) {
                val update = protocol.offerPcm(quiet, quiet.size)
                assertTrue(update.events.isEmpty())
                assertFalse("input_audio_buffer.commit" in update.types())
            }
            protocol.offerPcm(speech, speech.size)
            repeat(2) { protocol.offerPcm(quiet, quiet.size) }
            assertTrue("input_audio_buffer.commit" in protocol.offerPcm(quiet, quiet.size).types())
            val id = "turn-$index"
            protocol.receive(committed(id))
            assertEquals(listOf(CloudCaptionEvent.Final("다시 시작", id)), protocol.receive(final(id, "다시 시작")).events)
        }
    }

    @Test
    fun transientServerErrorsAreRecoverableButQuotaAndAuthenticationTakePriority() {
        fun error(code: String? = null, type: String? = null): CloudCaptionEvent {
            val details = JSONObject().put("code", code).put("type", type)
            return ready(CloudCaptionTask.TRANSLATE)
                .receive("""{"type":"error","error":$details}""").events.single()
        }
        assertEquals(CloudCaptionEvent.Error("server"), error(type = "server_error"))
        assertEquals(CloudCaptionEvent.Error("server"), error(code = "server_error"))
        assertEquals(CloudCaptionEvent.Error("quota"), error("insufficient_quota", "server_error"))
        assertEquals(CloudCaptionEvent.Error("auth"), error("invalid_api_key", "server_error"))
    }

    @Test
    fun protocolRejectsInvalidAudioAndMapsOnlyAllowlistedErrors() {
        val unsupportedFrame = ready(CloudCaptionTask.TRANSLATE)
        assertEquals(
            listOf(CloudCaptionEvent.Error("config")),
            unsupportedFrame.offerPcm(ByteArray(3), 3).events
        )
        assertEquals(
            listOf(CloudCaptionEvent.Error("quota")),
            ready(CloudCaptionTask.TRANSCRIBE).receive("""{"type":"error","error":{"code":"insufficient_quota"}}""").events
        )
        assertEquals(
            listOf(CloudCaptionEvent.Error("auth")),
            ready(CloudCaptionTask.TRANSLATE).receive("""{"type":"error","error":{"code":"invalid_api_key"}}""").events
        )
        assertEquals(
            listOf(CloudCaptionEvent.Error("upstream")),
            ready(CloudCaptionTask.TRANSCRIBE).receive("""{"type":"error","error":{"message":"should never be forwarded"}}""").events
        )
    }

    private fun ready(task: CloudCaptionTask): OpenAiRealtimeProtocol =
        OpenAiRealtimeProtocol(task, "auto").also {
            assertEquals(OpenAiProtocolUpdate(), it.receive("""{"type":"session.created"}"""))
            assertEquals(listOf(CloudCaptionEvent.Ready), it.receive("""{"type":"session.updated"}""").events)
        }

    private fun OpenAiProtocolUpdate.types() = outbound.map { JSONObject(it).getString("type") }

    private fun committed(id: String) = """{"type":"input_audio_buffer.committed","item_id":"$id"}"""

    private fun final(id: String, text: String) =
        """{"type":"conversation.item.input_audio_transcription.completed","item_id":"$id","transcript":"$text"}"""

    private fun samples(vararg values: Int): ByteArray =
        ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            values.forEach { putShort(it.toShort()) }
        }.array()

    private fun fillSpeech(bytes: ByteArray) {
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            while (hasRemaining()) putShort(1000.toShort())
        }
    }
}
