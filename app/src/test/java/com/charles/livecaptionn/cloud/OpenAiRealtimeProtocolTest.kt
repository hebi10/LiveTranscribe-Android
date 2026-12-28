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
