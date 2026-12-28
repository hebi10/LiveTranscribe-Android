package com.charles.livecaptionn.speech

import com.charles.livecaptionn.cloud.CloudCaptionEvent
import com.charles.livecaptionn.cloud.CloudCaptionSession
import com.charles.livecaptionn.cloud.CloudCaptionTask
import com.charles.livecaptionn.cloud.OpenAiRealtimeProtocol
import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.service.applyDirectCaption
import com.charles.livecaptionn.settings.CaptionTask
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class RecognitionOrderTest {
    @Test fun laterTurnCanFinishFirstWithoutReversingTwoSubtitlesOrCreatingEmptyRows() = runTest {
        val decoder = OpenAiRealtimeProtocol(CloudCaptionTask.TRANSCRIBE, "auto")
        lateinit var deliver: (CloudCaptionEvent) -> Unit
        var next = 0L
        var state = CaptionRuntimeState(captionTask = CaptionTask.TRANSCRIBE)
        val stream = CloudSpeechPipeline(
            createSession = { _, _, callback ->
                deliver = callback
                object : CloudCaptionSession {
                    override fun start() = true
                    override fun offerPcm(bytes: ByteArray, length: Int): Boolean {
                        decoder.offerPcm(bytes, length)
                        return true
                    }
                    override fun abort() {}
                    override suspend fun finish() = true
                }
            },
            task = CloudCaptionTask.TRANSCRIBE,
            language = "auto",
            nextId = { ++next },
            publish = { id, text, final -> state = applyDirectCaption(state, id, text, final) },
            discardDrafts = {},
            onFailure = { fail(it) }
        )
        fun receive(json: String) = decoder.receive(json).events.forEach(deliver)
        val start = async(start = CoroutineStart.UNDISPATCHED) { stream.awaitReady() }
        receive("""{"type":"session.updated"}""")
        assertTrue(start.await())
        for (id in listOf("one", "two")) {
            assertTrue(stream.offerPcm(ByteArray(6400) { 7 }, 6400))
            repeat(3) { assertTrue(stream.offerPcm(ByteArray(6400), 6400)) }
            receive("""{"type":"input_audio_buffer.committed","item_id":"$id"}""")
        }
        assertTrue(state.transcriptLines.isEmpty())
        receive("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"two","transcript":"second"}""")
        assertEquals("second", state.originalText)
        receive("""{"type":"conversation.item.input_audio_transcription.delta","item_id":"one","delta":"fir"}""")
        assertEquals(listOf("fir", "second"), state.transcriptLines.map { it.originalText })
        receive("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"one","transcript":"first"}""")
        receive("""{"type":"conversation.item.input_audio_transcription.delta","item_id":"two","delta":"late"}""")
        assertEquals(listOf("first", "second"), state.transcriptLines.map { it.originalText })
        assertTrue(state.transcriptLines.all { it.isFinal })
        assertEquals(2L, next)
        stream.abort()
    }

    @Test fun longRunningSessionKeepsAPendingTurnWhileEvictingCompletedTurns() {
        var next = 0L
        var lastLine = 0L
        val buffer = CloudCaptionBuffer(CloudCaptionTask.TRANSCRIBE, { ++next }) { id, _, _ -> lastLine = id }
        buffer.committed("pending")
        repeat(200) {
            buffer.committed("new-$it")
            buffer.final(CloudCaptionEvent.Final("new", "new-$it"))
        }
        buffer.final(CloudCaptionEvent.Final("old", "pending"))
        assertEquals(1L, lastLine)
        assertEquals(201L, next)
    }
}
