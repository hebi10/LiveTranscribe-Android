package com.charles.livecaptionn.cloud

import com.charles.livecaptionn.comic.ComicAuthBlocked
import com.charles.livecaptionn.comic.ComicQuotaExceeded
import com.charles.livecaptionn.comic.ComicUsageConflict
import java.io.IOException
import kotlinx.coroutines.test.runTest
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
        assertEquals("time_exhausted", captionHandshakeError(402))
        assertEquals("busy", captionHandshakeError(409))
        assertEquals("auth", captionHandshakeError(401))
        assertEquals("auth", captionHandshakeError(403))
        assertEquals("quota", captionHandshakeError(429))
        assertEquals("audio_wait", captionHandshakeError(429, retryAfter = true, recovery = "audio_wait"))
        assertEquals("quota", captionHandshakeError(429, retryAfter = true, recovery = "other"))
        assertEquals("config", captionHandshakeError(424))
        assertEquals("config", captionHandshakeError(302))
        assertEquals("server", captionHandshakeError(503))
        assertEquals("quota", captionHandshakeError(503, retryAfter = true))
        assertEquals("connection", captionHandshakeError(null))
    }

    @Test fun translationTicketCoversTheExactRequestPostedToTheRelay() = runTest {
        val body = ticketPayload(CloudCaptionTask.TRANSLATE, "auto", installation, nonce)
        val request = OpenAiCaptionTransport(origin, metered = false).ticketRequest(body)
        val raw = okio.Buffer().also { request.body!!.writeTo(it) }.readByteArray()
        assertTrue(body.contentEquals(raw))
        assertEquals("translate", JSONObject(raw.decodeToString()).getString("task"))
    }

    @Test fun payloadIncludesLanguageAndFreshNonce() {
        val body = ticketPayload(CloudCaptionTask.TRANSCRIBE, "en", installation, nonce)
        assertEquals(nonce, JSONObject(body.decodeToString()).getString("nonce"))
        assertEquals("en", JSONObject(body.decodeToString()).getString("language"))
        val other = ticketPayload(CloudCaptionTask.TRANSLATE, "auto", installation)
        assertEquals("translate", JSONObject(other.decodeToString()).getString("task"))
        assertFalse(other.contentEquals(ticketPayload(CloudCaptionTask.TRANSLATE, "auto", installation)))
        assertThrows(IllegalArgumentException::class.java) {
            ticketPayload(CloudCaptionTask.TRANSLATE, "fr", installation)
        }
    }

    @Test fun requestsOnlyUseConfiguredOriginAndScopedHeaders() = runTest {
        val client = OpenAiCaptionTransport(origin, metered = false)
        val body = ticketPayload(CloudCaptionTask.TRANSCRIBE, "ja", installation)
        val issue = client.ticketRequest(body)
        assertEquals("$origin/v1/free/ticket", issue.url.toString())
        assertEquals("POST", issue.method)
        assertNull(issue.header("X-Play-Integrity"))
        assertNull(issue.header("Authorization"))
        val comic = client.comicPageRequest("ja", listOf("テスト"), installation)
        assertEquals("$origin/v1/free/comic", comic.url.toString())
        assertEquals("POST", comic.method)
        assertNull(comic.header("X-Play-Integrity"))
        assertNull(comic.header("Authorization"))
        val stream = client.streamRequest(ticket, installation)
        assertTrue(stream.url.isHttps)
        assertEquals("$origin/v1/free/stream", stream.url.toString())
        assertEquals("Bearer $ticket", stream.header("Authorization"))
        assertEquals(installation, stream.header("X-Installation-Id"))
        assertNull(stream.header("X-Play-Integrity"))
        assertThrows(IllegalArgumentException::class.java) { client.streamRequest("invalid", installation) }
    }

    @Test fun accountAuthenticationIsScopedToTicketAndComicPostsAndRefreshedOnReconnect() = runTest {
        val client = OpenAiCaptionTransport(origin, metered = true)
        var generation = 0
        val account = TranslationAccount({ "one" }) { "fake-${++generation}" }
        val body = ticketPayload(CloudCaptionTask.TRANSLATE, "auto", installation)
        val first = client.ticketRequest(body, account)
        assertEquals("Bearer fake-1", first.header("Authorization"))
        assertNull(first.header("X-Usage-Id"))
        assertEquals("Bearer fake-2", client.ticketRequest(body, account).header("Authorization"))
        for (kind in ComicUsageKind.entries) {
            val usage = ComicUsage(account, kind, nonce)
            val comic = client.comicPageRequest("en", listOf("Hello"), installation, usage)
            assertEquals("Bearer fake-${kind.ordinal + 3}", comic.header("Authorization"))
            assertEquals(if (kind == ComicUsageKind.IMAGE) "image" else "comic", comic.header("X-Usage-Kind"))
            assertEquals(nonce, comic.header("X-Usage-Id"))
            val raw = okio.Buffer().also { comic.body!!.writeTo(it) }.readUtf8()
            assertFalse(raw.contains(nonce))
            assertFalse(raw.contains("fake-"))
        }
        val stream = client.streamRequest(ticket, installation)
        assertEquals("Bearer $ticket", stream.header("Authorization"))
        assertNull(stream.header("X-Usage-Id"))
        assertNull(stream.header("X-Usage-Kind"))
    }

    @Test fun missingOrSwitchedAccountsNeverProduceAnAnonymousMeteredRequest() = runTest {
        val relay = OpenAiCaptionTransport(origin, metered = true)
        val body = ticketPayload(CloudCaptionTask.TRANSLATE, "auto", installation)
        var owner = "one"
        val switched = TranslationAccount({ owner }) { owner = "two"; "fake" }
        val missing = TranslationAccount({ "one" }) { null }
        for (account in listOf(null, missing, switched)) {
            assertTrue(runCatching { relay.ticketRequest(body, account) }.exceptionOrNull() is ComicAuthBlocked)
            val usage = account?.let { ComicUsage(it, ComicUsageKind.COMIC) }
            assertTrue(runCatching {
                relay.comicPageRequest("ja", listOf("はい"), installation, usage)
            }.exceptionOrNull() is ComicAuthBlocked)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ComicUsage(switched, ComicUsageKind.IMAGE, "not-an-id")
        }
    }

    @Test fun accountQuotaAndReservationConflictsAreNotOrdinaryRateLimits() {
        assertTrue(comicHttpFailure(429, "image_limit", null) is ComicQuotaExceeded)
        assertTrue(comicHttpFailure(402, null, null) is ComicQuotaExceeded)
        assertTrue(comicHttpFailure(409, null, null) is ComicUsageConflict)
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

    @Test fun whitelistedRelayCodesOnlyAreExposed() {
        for (code in listOf("auth","quota","config","connection","server","upstream","unknown")) {
            val protocol = OpenAiRealtimeProtocol(CloudCaptionTask.TRANSLATE, "auto")
            val update = protocol.receive("""{"type":"error","error":{"code":"relay_$code","message":"private"}}""")
            val expected = if (code == "unknown") "upstream" else code
            assertEquals(listOf(CloudCaptionEvent.Error(expected)), update.events)
        }
    }
}
