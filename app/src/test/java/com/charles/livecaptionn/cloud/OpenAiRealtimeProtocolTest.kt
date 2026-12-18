package com.charles.livecaptionn.cloud

import org.junit.Assert.*
import org.junit.Test

class OpenAiRealtimeProtocolTest {
    @Test fun rejectsMalformedEventsAndDistinguishesReadinessFromDrain() {
        assertEquals(CloudCaptionEvent.Ready, relayEvent("""{"type":"ready"}"""))
        assertEquals(CloudCaptionEvent.Closed, relayEvent("""{"type":"closed"}"""))
        assertEquals(CloudCaptionEvent.Error("balance"), relayEvent("""{"type":"error","code":"balance"}"""))
        assertThrows(Exception::class.java) { relayEvent("""{"type":"caption","text":"partial"}""") }
        assertThrows(Exception::class.java) { relayEvent("""{"type":"unknown"}""") }
    }
}
