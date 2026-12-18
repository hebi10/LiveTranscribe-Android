package com.charles.livecaptionn.cloud

import org.junit.Assert.*
import org.junit.Test

class OpenAiCaptionTransportTest {
    @Test fun handshakeSeparatesConnectionBalanceAndIdentityFailures() {
        assertEquals("auth", captionHandshakeError(401))
        assertEquals("balance", captionHandshakeError(402))
        assertEquals("busy", captionHandshakeError(409))
        assertEquals("quota", captionHandshakeError(429))
        assertEquals("upstream", captionHandshakeError(503))
        assertEquals("connection", captionHandshakeError(null))
        assertThrows(IllegalArgumentException::class.java) { RelayTransport().request("") }
    }
}
