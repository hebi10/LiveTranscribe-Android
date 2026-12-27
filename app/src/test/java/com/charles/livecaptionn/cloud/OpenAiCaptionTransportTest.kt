package com.charles.livecaptionn.cloud

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiCaptionTransportTest {
    private val origin = "https://relay.example.org"
    private val installation = "12345678-1234-4123-8abc-0123456789ab"
    private val nonce = "87654321-4321-4321-bcde-9876543210ab"
    private val ticket = "A".repeat(43)

    @Test fun publicVoiceUsesNoProofAndOnlyItsOwnSingleUseTicket() = runBlocking {
        val client = OpenAiCaptionTransport(origin) { error("No Play check for public voice") }
        val nonces = mutableSetOf<String>()
        for (task in listOf(CloudCaptionTask.TRANSLATE, CloudCaptionTask.TRANSCRIBE)) {
            val request = client.publicTicketRequest(task, "auto", installation)
            assertEquals("$origin/v1/public/ticket", request.url.toString())
            assertEquals("POST", request.method)
            assertEquals(setOf("Cache-Control"), request.headers.names())
            val raw = okio.Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            val payload = JSONObject(raw)
            assertEquals(4, payload.length())
            assertEquals(task.name.lowercase(), payload.getString("task"))
            assertEquals(installation, payload.getString("installation"))
            assertTrue(nonces.add(payload.getString("nonce")))
            val stream = client.publicStreamRequest(ticket, installation)
            assertEquals("$origin/v1/public/stream", stream.url.toString())
            assertEquals("Bearer $ticket", stream.header("Authorization"))
            assertEquals(installation, stream.header("X-Installation-Id"))
            assertNull(stream.header("X-Play-Integrity"))
        }
        assertThrows(IllegalArgumentException::class.java) { client.publicStreamRequest("bad", installation) }
        Unit
    }

    @Test fun publicTicketFailureDoesNotStartPlayRecoveryOrSwitchAccounts() {
        assertEquals("config", publicTicketFailure(404, false).code)
        assertEquals("auth", publicTicketFailure(403, false).code)
        assertFalse(publicTicketFailure(403, false).renew)
        assertEquals("quota", publicTicketFailure(429, false).code)
        assertEquals("server", publicTicketFailure(503, false).code)
        assertEquals("quota", publicTicketFailure(503, true).code)
    }

    @Test fun onlyAnOverlappingComicPageCanBeResent() {
        assertTrue(canRetryComic("page_busy", null))
        assertFalse(canRetryComic("page_busy", "30"))
        assertFalse(canRetryComic(null, null))
        assertFalse(canRetryComic("quota", null))
    }

    @Test fun comicFailuresRespectServerWaitAndKeepTransientErrorsRecoverable() {
        val now = 1_700_000_000_000L
        assertEquals(30_000L, comicRetryDelay("30", now))
        assertEquals(10_000L, comicRetryDelay("Tue, 14 Nov 2023 22:13:30 GMT", now))
        assertEquals(0L, comicRetryDelay(null, now))
        assertEquals(0L, comicRetryDelay("invalid", now))
        assertEquals(1_800_000L, comicRetryDelay("99999999999999", now))
        for (status in listOf(401, 403, 424)) {
            assertTrue(comicHttpFailure(status, null, null) is com.charles.livecaptionn.comic.ComicAuthBlocked)
        }
        assertEquals(IOException::class.java, comicHttpFailure(502, null, null).javaClass)
        val limited = comicHttpFailure(503, null, "12") as com.charles.livecaptionn.comic.ComicRateLimited
        assertEquals(12_000L, limited.retryAfterMs)
        assertFalse(limited.retryAllowed)
    }

    @Test fun handshakeFailuresSeparateTransientFromPermanentErrors() {
        assertEquals("auth", captionHandshakeError(401))
        assertEquals("auth", captionHandshakeError(403))
        assertEquals("app_check", ticketFailure(403, null).code)
        assertEquals("quota", ticketFailure(503, null, retryAfter = true).code)
        assertEquals("server", ticketFailure(503, null).code)
        assertEquals("quota", captionHandshakeError(429))
        assertEquals("config", captionHandshakeError(424))
        assertEquals("config", captionHandshakeError(302))
        assertEquals("server", captionHandshakeError(503))
        assertEquals("quota", captionHandshakeError(503, retryAfter = true))
        assertEquals("connection", captionHandshakeError(null))
    }

    @Test fun translationTicketCoversTheExactRequestPostedToTheRelay() {
        val body = ticketPayload(CloudCaptionTask.TRANSLATE, "auto", installation, nonce)
        val request = OpenAiCaptionTransport(origin) { null }.ticketRequest(body, "P".repeat(120))
        val raw = okio.Buffer().also { request.body!!.writeTo(it) }.readByteArray()
        val prefix = "livetranscribe-free-v1\n" + request.method + "\n" + request.url.encodedPath + "\n"
        val expected = java.security.MessageDigest.getInstance("SHA-256")
            .digest(prefix.encodeToByteArray() + raw).joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(expected, relayRequestHash(body))
        assertEquals("translate", JSONObject(raw.decodeToString()).getString("task"))
    }

    @Test fun proofCoversExactBytesAndFreshNonce() {
        val body = ticketPayload(CloudCaptionTask.TRANSCRIBE, "en", installation, nonce)
        assertEquals("3148b162a7842c25b848392c30fbebe406130a65d327db16d11b81244d45dce1",
            relayRequestHash("""{"task":"transcribe","language":"en","installation":"$installation","nonce":"$nonce"}""".encodeToByteArray()))
        assertEquals(nonce, JSONObject(body.decodeToString()).getString("nonce"))
        assertEquals("en", JSONObject(body.decodeToString()).getString("language"))
        val other = ticketPayload(CloudCaptionTask.TRANSLATE, "auto", installation)
        assertEquals("translate", JSONObject(other.decodeToString()).getString("task"))
        assertFalse(other.contentEquals(ticketPayload(CloudCaptionTask.TRANSLATE, "auto", installation)))
        assertThrows(IllegalArgumentException::class.java) {
            ticketPayload(CloudCaptionTask.TRANSLATE, "fr", installation)
        }
    }

    @Test fun requestsOnlyUseConfiguredOriginAndScopedHeaders() {
        val client = OpenAiCaptionTransport(origin) { null }
        val proof = "P".repeat(120)
        val body = ticketPayload(CloudCaptionTask.TRANSCRIBE, "ja", installation)
        val issue = client.ticketRequest(body, proof)
        assertEquals("$origin/v1/free/ticket", issue.url.toString())
        assertEquals("POST", issue.method)
        assertEquals(proof, issue.header("X-Play-Integrity"))
        assertNull(issue.header("Authorization"))
        val stream = client.streamRequest(ticket, installation)
        assertTrue(stream.url.isHttps)
        assertEquals("$origin/v1/free/stream", stream.url.toString())
        assertEquals("Bearer $ticket", stream.header("Authorization"))
        assertEquals(installation, stream.header("X-Installation-Id"))
        assertNull(stream.header("X-Play-Integrity"))
        assertThrows(IllegalArgumentException::class.java) { client.streamRequest("invalid", installation) }
    }

    @Test fun invalidOriginsAndTicketResponsesFailClosed() {
        for (url in listOf("", "http://relay.example.org", "$origin/path", "$origin?other=1",
            "https://localhost", "https://user@relay.example.org", "https://127.0.0.1", "$origin:8080")) {
            assertFalse(isRelayOrigin(url))
        }
        assertTrue(isRelayOrigin(origin))
        assertEquals(ticket, readRelayTicket("""{"ticket":"$ticket"}"""))
        for (invalid in listOf("html", "{}", """{"ticket":"$ticket!"}""", """{"ticket":"$ticket","audio":"x"}""")) {
            assertNull(readRelayTicket(invalid))
        }
    }

    private class Probe : OpenAiSocketListener {
        val result = CompletableDeferred<String>()
        override fun onOpen() { result.complete("opened") }
        override fun onMessage(text: String) { result.complete("unexpected") }
        override fun onDisconnected(code: String) { result.complete(code) }
    }

    @Test fun cancelledProofCannotOpenSocketOrPublishAnError() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val probe = Probe()
        val client = OpenAiCaptionTransport(origin) {
            started.complete(Unit)
            try { awaitCancellation() } finally { stopped.complete(Unit) }
        }
        val socket = client.connect(CloudCaptionTask.TRANSLATE, "auto", installation, probe)
        withTimeout(3000) { started.await() }
        assertFalse(socket.send("ignored"))
        socket.cancel()
        withTimeout(3000) { stopped.await() }
        assertFalse(probe.result.isCompleted)
    }

    @Test fun proofNetworkFailureCanRecoverButInvalidProofCannot() = runBlocking {
        for (network in listOf(false, true)) {
            val probe = Probe()
            val client = OpenAiCaptionTransport(origin) {
                if (network) throw IOException()
                null
            }
            val socket = client.connect(CloudCaptionTask.TRANSCRIBE, "auto", installation, probe)
            assertEquals(if (network) "connection" else "auth", withTimeout(3000) { probe.result.await() })
            socket.cancel()
        }
    }

    @Test fun whitelistedRelayCodesOnlyAreExposed() {
        for (code in listOf("auth","quota","config","connection","server","upstream","unknown")) {
            val protocol = OpenAiRealtimeProtocol(CloudCaptionTask.TRANSLATE, "auto")
            val update = protocol.receive("""{"type":"error","error":{"code":"relay_$code","message":"private"}}""")
            val expected = if (code == "unknown") "upstream" else code
            assertEquals(listOf(CloudCaptionEvent.Error(expected)), update.events)
        }
    }
}
