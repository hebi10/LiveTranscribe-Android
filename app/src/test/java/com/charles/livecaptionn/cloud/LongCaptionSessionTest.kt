package com.charles.livecaptionn.cloud

import com.charles.livecaptionn.speech.CloudSpeechPipeline
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LongCaptionSessionTest {
    private class Link(val listener: OpenAiSocketListener) : OpenAiSocket {
        var stopped = false
        var uploads = 0
        override val queuedBytes = 0L
        override fun send(text: String): Boolean {
            check(!stopped)
            if (JSONObject(text).getString("type") == "session.input_audio_buffer.append") uploads++
            return true
        }
        override fun close() { stopped = true }
        override fun cancel() { stopped = true }
    }

    @Test fun sixtyFiveVirtualMinutesRotateTwiceWithOnlyOneActiveSender() = runTest {
        val links = mutableListOf<Link>()
        val lines = mutableListOf<Long>()
        val errors = mutableListOf<String>()
        var next = 0L
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pipeline = CloudSpeechPipeline(
            createSession = { task, language, deliver ->
                OpenAiCaptionSession(task, language, connect = { listener ->
                    check(links.all { it.stopped })
                    OpenAiConnection.Connected(Link(listener).also(links::add))
                }, onEvent = deliver, timerDispatcher = dispatcher)
            },
            task = CloudCaptionTask.TRANSLATE, language = "auto",
            nextId = { ++next }, publish = { id, _, final -> if (final) lines += id },
            discardDrafts = {}, onFailure = errors::add, nowMs = { testScheduler.currentTime }
        )
        repeat(3) { turn ->
            val ready = async { pipeline.awaitReady() }
            if (turn > 0) testScheduler.advanceTimeBy(500)
            testScheduler.runCurrent()
            assertEquals(turn + 1, links.size)
            val link = links.last()
            link.listener.onOpen()
            link.listener.onMessage("""{"type":"session.updated"}""")
            assertTrue(ready.await())
            assertTrue(pipeline.offerPcm(ByteArray(3200), 3200))
            link.listener.onMessage("""{"type":"session.output_transcript.delta","delta":"완료!"}""")
            testScheduler.advanceTimeBy(if (turn < 2) 1_800_000 else 300_000)
            testScheduler.runCurrent()
            if (turn < 2) {
                assertFalse(pipeline.offerPcm(ByteArray(3200), 3200))
                link.listener.onMessage("""{"type":"session.output_transcript.delta","delta":"지연!"}""")
            }
        }
        assertTrue(pipeline.isReady)
        pipeline.abort()
        assertEquals(listOf(1L, 2L, 3L), lines)
        assertEquals(listOf(1, 1, 1), links.map { it.uploads })
        assertTrue(links.all { it.stopped })
        assertTrue(errors.isEmpty())
    }
}
