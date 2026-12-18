package com.charles.livecaptionn.cloud

import org.junit.Assert.*
import org.junit.Test

class RelayProtocolTest {
    @Test fun sendsMonotonicNetworkOrderHeaderAndOnlyValidPcm() {
        val bytes = byteArrayOf(3, 4, 5, 6)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 3, 4), relayFrame(0x01020304, bytes, 2))
        assertNull(relayFrame(0, bytes, 3))
        assertNull(relayFrame(1, bytes, 6))
        assertNull(relayFrame(2, bytes, 0))
        assertNull(relayFrame(3, ByteArray(32002), 32002))
    }

    @Test fun fullCaptionsAreReplacedByStableIdAndCarryBothTexts() {
        val event = relayEvent("""{"type":"caption","id":2,"original":"hi","text":"안녕","final":true}""")
        assertEquals(CloudCaptionEvent.Caption("2", "hi", "안녕", true), event)
        assertEquals(CloudCaptionEvent.Balance(0), relayEvent("""{"type":"balance","remainingMs":0}"""))
        assertThrows(Exception::class.java) { relayEvent("""{"type":"balance"}""") }
    }
}
