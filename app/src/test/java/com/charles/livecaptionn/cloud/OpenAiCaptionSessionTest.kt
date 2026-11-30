package com.charles.livecaptionn.cloud

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiCaptionSessionTest {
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
        provider.queuedBytes = 63_999
        assertFalse(provider.session.offerPcm(ByteArray(3_200)))
        provider.message("""{"type":"session.output_transcript.delta","delta":"늦은 자막"}""")
        assertTrue(provider.canceled)
        assertEquals(listOf("session.update"), provider.messageTypes())
        assertEquals(listOf(CloudCaptionEvent.Ready, CloudCaptionEvent.Error("connection")), provider.events)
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
    fun finishTimeoutCancelsWithoutACompletedResult() = runTest {
        val provider = FakeProvider(finishTimeoutMs = 1)
        provider.ready()

        assertFalse(provider.session.finish())
        assertTrue(provider.canceled)
        assertFalse(provider.closed)
        assertEquals(listOf(CloudCaptionEvent.Ready, CloudCaptionEvent.Error("connection")), provider.events)
    }

    @Test
    fun durationLimitStopsEvenAnIdleReadySession() = runBlocking {
        val provider = FakeProvider(maxSessionMs = 10)
        provider.ready()

        assertEquals(CloudCaptionEvent.Error("quota"), withTimeout(3_000) { provider.error.await() })
        assertTrue(provider.canceled)
        assertFalse(provider.session.offerPcm(ByteArray(3_200)))
    }

    private class FakeProvider(finishTimeoutMs: Long = 4_000, maxSessionMs: Long = 30 * 60_000) : OpenAiSocket {
        private lateinit var listener: OpenAiSocketListener
        private val writes = mutableListOf<String>()
        val events = mutableListOf<CloudCaptionEvent>()
        val error = CompletableDeferred<CloudCaptionEvent.Error>()
        val session = OpenAiCaptionSession(CloudCaptionTask.TRANSLATE, "auto", connect = {
            listener = it
            OpenAiConnection.Connected(this)
        }, onEvent = {
            events += it
            if (it is CloudCaptionEvent.Error) error.complete(it)
        }, finishTimeoutMs = finishTimeoutMs, maxSessionMs = maxSessionMs)

        override var queuedBytes = 0L
        var canceled = false
        var closed = false

        fun message(text: String) = listener.onMessage(text)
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
