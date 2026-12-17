package com.charles.livecaptionn.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiCaptionTransportTest {
    @Test fun handshakeFailuresSeparateProviderOutagesFromNetworkAndKeyProblems() {
        assertEquals("auth", captionHandshakeError(401))
        assertEquals("auth", captionHandshakeError(403))
        assertEquals("quota", captionHandshakeError(429))
        assertEquals("upstream", captionHandshakeError(503))
        assertEquals("connection", captionHandshakeError(null))
    }

    @Test
    fun captionRequestsUseOnlyTheTwoFixedTlsEndpointsAndHeaderCredentials() {
        val transport = OpenAiCaptionTransport()
        val credential = "s" + "k-" + "A".repeat(24)
        val safetyId = "1234567890abcdef1234567890abcdef"
        val translation = transport.request(CloudCaptionTask.TRANSLATE, credential, safetyId)
        val transcription = transport.request(CloudCaptionTask.TRANSCRIBE, credential, safetyId)

        assertEquals("https://api.openai.com/v1/realtime/translations?model=gpt-realtime-translate",
            translation.url.toString())
        assertEquals("https://api.openai.com/v1/realtime?intent=transcription", transcription.url.toString())
        for (request in listOf(translation, transcription)) {
            assertTrue(request.url.isHttps)
            assertEquals("Bearer $credential", request.header("Authorization"))
            assertEquals(safetyId, request.header("OpenAI-Safety-Identifier"))
            assertFalse(request.url.toString().contains(credential))
        }
    }
}
