package com.charles.livecaptionn.cloud

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayCaptionSessionTest {
    @Test
    fun offersOnlyCompletePcmSamplesAfterReadyAndWithinFrameLimit() {
        val relay = FakeRelay(CloudCaptionTask.TRANSLATE)
        assertTrue(relay.session.start())
        assertFalse(relay.session.offerPcm(ByteArray(3_200)))
        relay.message("""{"type":"ready"}""")
        assertFalse(relay.session.offerPcm(ByteArray(6_402)))
        assertFalse(relay.session.offerPcm(ByteArray(3)))
        assertFalse(relay.session.offerPcm(ByteArray(4), 6))
        assertTrue(relay.session.offerPcm(byteArrayOf(2, 4, 9, 9), 2))

        assertEquals(listOf(CloudCaptionEvent.Ready), relay.events)
        assertEquals(listOf(listOf<Byte>(2, 4)), relay.audio)
        relay.session.abort()
    }

    @Test
    fun slowTransportCannotBufferMoreThanOneSecondOfAudio() {
        val relay = FakeRelay(CloudCaptionTask.TRANSLATE)
        relay.session.start()
        relay.message("""{"type":"ready"}""")
        relay.queuedBytes = 28_800

        assertTrue(relay.session.offerPcm(ByteArray(3_200)))
        assertFalse(relay.session.offerPcm(ByteArray(2)))
        assertFalse(relay.session.offerPcm(ByteArray(2)))

        assertEquals(1, relay.audio.size)
        assertTrue(relay.cancelled)
        assertEquals(listOf(CloudCaptionEvent.Ready, CloudCaptionEvent.Error("connection")), relay.events)
    }

    @Test
    fun finishStopsAudioImmediatelyAndAllowsServerFinalBeforeClosed() = runTest {
        val relay = FakeRelay(CloudCaptionTask.TRANSCRIBE)
        relay.session.start()
        relay.message("""{"type":"ready"}""")

        val finished = async(start = CoroutineStart.UNDISPATCHED) { relay.session.finish() }
        assertFalse(relay.session.offerPcm(ByteArray(2)))
        assertFalse(finished.isCompleted)
        relay.message("""{"type":"delta","text":"exa","id":"item-1"}""")
        relay.message("""{"type":"final","text":"example","id":"item-1"}""")
        relay.message("""{"type":"closed"}""")

        assertTrue(finished.await())
        assertEquals(1, relay.finishCount)
        assertTrue(relay.closed)
        assertEquals(listOf(
            CloudCaptionEvent.Ready,
            CloudCaptionEvent.Delta("exa", "item-1"),
            CloudCaptionEvent.Final("example", "item-1"),
            CloudCaptionEvent.Closed,
        ), relay.events)
    }

    @Test
    fun abortCancelsAndDiscardsLateEventsWithoutSendingFinish() = runTest {
        val relay = FakeRelay(CloudCaptionTask.TRANSLATE)
        relay.session.start()
        relay.message("""{"type":"ready"}""")
        relay.session.abort()
        relay.message("""{"type":"delta","text":"늦은 자막"}""")
        relay.disconnected()

        assertTrue(relay.cancelled)
        assertFalse(relay.session.offerPcm(ByteArray(2)))
        assertFalse(relay.session.finish())
        assertEquals(0, relay.finishCount)
        assertEquals(listOf(CloudCaptionEvent.Ready), relay.events)
    }

    @Test
    fun translatedDeltaKeepsWhitespaceAndUntrustedErrorsAreNeverForwarded() {
        val relay = FakeRelay(CloudCaptionTask.TRANSLATE)
        relay.session.start()
        relay.message("""{"type":"ready"}""")
        relay.message("""{"type":"delta","text":" 번역"}""")
        relay.message("""{"type":"error","code":"raw provider text"}""")
        relay.disconnected()

        assertEquals(listOf(
            CloudCaptionEvent.Ready,
            CloudCaptionEvent.Delta(" 번역", null),
            CloudCaptionEvent.Error("upstream"),
        ), relay.events)
    }

    @Test
    fun serverCannotPublishAsrEventsWithoutAnItemId() {
        val relay = FakeRelay(CloudCaptionTask.TRANSCRIBE)
        relay.session.start()
        relay.message("""{"type":"ready"}""")
        relay.message("""{"type":"delta","text":"missing identifier"}""")
        assertEquals(listOf(CloudCaptionEvent.Ready, CloudCaptionEvent.Error("upstream")), relay.events)
        assertTrue(relay.cancelled)
    }

    @Test
    fun finishTimeoutAbortsTheLinkAndDoesNotAcknowledgeACompletedSession() = runTest {
        val relay = FakeRelay(CloudCaptionTask.TRANSLATE, finishTimeoutMs = 1)
        relay.session.start()
        relay.message("""{"type":"ready"}""")

        assertFalse(relay.session.finish())
        assertTrue(relay.cancelled)
        assertFalse(relay.closed)
        assertEquals(listOf(CloudCaptionEvent.Ready, CloudCaptionEvent.Error("connection")), relay.events)
    }

    @Test
    fun rejectedStartReportsSymbolicErrorWithoutAcceptingAudio() = runTest {
        val events = mutableListOf<CloudCaptionEvent>()
        val session = RelayCaptionSession(CloudCaptionTask.TRANSLATE, connect = {
            RelayConnection.Rejected("auth")
        }, onEvent = events::add)

        assertFalse(session.start())
        assertFalse(session.finish())
        assertFalse(session.offerPcm(ByteArray(2)))
        assertEquals(listOf(CloudCaptionEvent.Error("auth")), events)
    }

    private class FakeRelay(task: CloudCaptionTask, finishTimeoutMs: Long = 10_000) : RelaySocket {
        private lateinit var listener: RelaySocketListener
        val events = mutableListOf<CloudCaptionEvent>()
        val session = RelayCaptionSession(task, connect = {
            listener = it
            RelayConnection.Connected(this)
        }, onEvent = events::add, finishTimeoutMs = finishTimeoutMs)

        val audio = mutableListOf<List<Byte>>()
        override var queuedBytes: Long = 0
        var finishCount = 0
        var cancelled = false
        var closed = false

        fun message(text: String) = listener.onMessage(text)
        fun disconnected() = listener.onDisconnected("connection")

        override fun sendPcm(bytes: ByteArray, length: Int): Boolean {
            queuedBytes += length
            audio += bytes.take(length)
            return true
        }

        override fun sendFinish(): Boolean {
            finishCount++
            return true
        }

        override fun close() { closed = true }
        override fun cancel() { cancelled = true }
    }
}
