package com.charles.livecaptionn.cloud

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TicketRecoveryTest {
    private val installation = "12345678-1234-4123-8abc-0123456789ab"
    private val hashes = mutableListOf<String>()
    private val denied = mutableListOf<Boolean>()
    private val posted = mutableListOf<ByteArray>()

    private fun proof(hash: String): RelayProof {
        hashes += hash
        return RelayProof("proof-" + hashes.size) { offer -> denied += offer }
    }

    @Test fun staleVerdictGetsOneNewNonceAndNewProofBeforeAnySocket() = runTest {
        val result = issueTicket(CloudCaptionTask.TRANSLATE, "auto", installation, ::proof) { body, token ->
            posted += body
            assertEquals("proof-" + posted.size, token)
            assertEquals(hashes.last(), relayRequestHash(body))
            if (posted.size == 1) ticketFailure(403, "refresh") else TicketResult.Granted("A".repeat(43))
        }
        assertTrue(result is TicketResult.Granted)
        assertEquals(listOf(false), denied)
        assertEquals(2, hashes.distinct().size)
        val messages = posted.map { JSONObject(it.decodeToString()) }
        assertEquals(2, messages.map { it.getString("nonce") }.distinct().size)
        messages.forEach {
            assertEquals(installation, it.getString("installation"))
            assertEquals("translate", it.getString("task"))
            assertEquals("auto", it.getString("language"))
        }
    }

    @Test fun oldRelayGetsOneFreshRequestAndOffersPlayRepairOnPersistentDenial() = runTest {
        val result = issueTicket(CloudCaptionTask.TRANSLATE, "auto", installation, ::proof) { _, _ ->
            ticketFailure(403, null)
        }
        assertEquals("app_check", (result as TicketResult.Failed).code)
        assertEquals(listOf(false, true), denied)
        assertEquals(2, hashes.distinct().size)
    }

    @Test fun repeatedTemporaryRejectionTerminatesAndNeverOpensASocket() = runTest {
        val result = issueTicket(CloudCaptionTask.TRANSCRIBE, "ja", installation, ::proof) { _, _ ->
            ticketFailure(403, "refresh")
        }
        assertEquals("play_refresh", (result as TicketResult.Failed).code)
        assertEquals(listOf(false, true), denied)
        assertEquals(2, hashes.size)
    }

    @Test fun explicitDenialsAreTerminalAndOnlySafeActionsAreExposed() = runTest {
        for ((action, code) in mapOf("account" to "play_account", "device" to "play_device",
            "app" to "play_app", "unexpected" to "app_check", "request" to "app_check")) {
            hashes.clear()
            denied.clear()
            val result = issueTicket(CloudCaptionTask.TRANSLATE, "auto", installation, ::proof) { _, _ ->
                ticketFailure(403, action)
            }
            assertEquals(code, (result as TicketResult.Failed).code)
            assertEquals(1, hashes.size)
            assertEquals(listOf(true), denied)
        }
        assertEquals("auth", ticketFailure(401, "device").code)
        assertEquals("quota", ticketFailure(429, "refresh").code)
        assertFalse(ticketFailure(403, "refresh", retryAfter = true).renew)
    }

    @Test fun unavailableSecondProviderKeepsTheOriginalRecoveryOptionAndNeverReposts() = runTest {
        for (hint in listOf("refresh", null)) {
            hashes.clear()
            denied.clear()
            var requests = 0
            val result = issueTicket(CloudCaptionTask.TRANSLATE, "auto", installation, {
                if (hashes.isEmpty()) proof(it) else null
            }) { _, _ ->
                requests++
                ticketFailure(403, hint)
            }
            assertEquals(if (hint == null) "app_check" else "play_refresh", (result as TicketResult.Failed).code)
            assertTrue(denied.last())
            assertEquals(1, requests)
        }
    }

    @Test fun pauseWhileRenewingDoesNotPostTwice() = runTest {
        val second = CompletableDeferred<Unit>()
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            issueTicket(CloudCaptionTask.TRANSLATE, "auto", installation, {
                if (hashes.isNotEmpty()) { second.complete(Unit); awaitCancellation() }
                proof(it)
            }) { body, _ ->
                posted += body
                ticketFailure(403, "refresh")
            }
        }
        second.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(1, posted.size)
    }
}
