package com.charles.livecaptionn.cloud

import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayCaptionTransportTest {
    @Test
    fun onlyAFixedHttpsOriginCanConfigureTheRelay() {
        assertNotNull(RelayCaptionTransport.create("https://captions.example.test"))
        assertNotNull(RelayCaptionTransport.create("https://captions.example.test/"))
        for (invalid in listOf(
            "", " captions.example.test", "http://captions.example.test", "wss://captions.example.test",
            "https://name@captions.example.test", "https://captions.example.test/path",
            "https://captions.example.test/?host=elsewhere", "https://captions.example.test/#extra",
            "https://captions.example.test/../", "https://captions.example.test\\extra",
        )) {
            assertNull(invalid, RelayCaptionTransport.create(invalid))
        }
    }

    @Test
    fun pairingAndStreamingUseOnlyTheConfiguredAuthorityAndExactRoutes() {
        val transport = checkNotNull(RelayCaptionTransport.create("https://captions.example.test"))
        val dummy = "A".repeat(43)
        val pair = transport.pairingRequest("TestPairCode0001")
        val revoke = transport.revocationRequest(dummy)
        val stream = transport.streamingRequest(CloudCaptionTask.TRANSCRIBE, "ja", dummy)
        val body = Buffer()
        pair.body?.writeTo(body)

        assertEquals("POST", pair.method)
        assertEquals("https://captions.example.test/v1/pair", pair.url.toString())
        assertEquals("""{"code":"TestPairCode0001"}""", body.readUtf8())
        assertNull(pair.header("Authorization"))
        assertEquals("DELETE", revoke.method)
        assertEquals(pair.url, revoke.url)
        assertEquals("Bearer $dummy", revoke.header("Authorization"))
        assertTrue(stream.url.isHttps)
        assertEquals("https://captions.example.test/v1/stream?task=transcribe&language=ja", stream.url.toString())
        assertEquals("Bearer $dummy", stream.header("Authorization"))
        assertFalse(stream.url.toString().contains(dummy))
    }
}
