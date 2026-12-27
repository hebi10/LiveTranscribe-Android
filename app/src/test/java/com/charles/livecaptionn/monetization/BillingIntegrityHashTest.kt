package com.charles.livecaptionn.monetization

import com.google.android.play.core.integrity.model.StandardIntegrityErrorCode
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BillingIntegrityHashTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun relayTimeoutIsRecoverableButCompletedMissingProofRemainsMissing() = runTest {
        assertNull(awaitIntegrityRequest<String?>(relay = true) { null })
        val elapsed = testScheduler.currentTime
        val failure = runCatching {
            awaitIntegrityRequest(relay = true) {
                delay(INTEGRITY_TIMEOUT_MS + 1)
                "late proof"
            }
        }.exceptionOrNull()
        assertEquals(IOException::class.java, failure?.javaClass)
        assertEquals(INTEGRITY_TIMEOUT_MS, testScheduler.currentTime - elapsed)
        assertEquals("fresh proof", awaitIntegrityRequest(relay = true) { "fresh proof" })
        assertNull(awaitIntegrityRequest(relay = false) {
            delay(INTEGRITY_TIMEOUT_MS + 1)
            "late proof"
        })
    }

    @Test fun cancelledRelayWaiterReusesOnlyTheUnfinishedPlayPreparation() = runTest {
        val preparation = IntegrityPreparation<String> { 500L }
        val result = CompletableDeferred<String>()
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            preparation.await(relay = true) { result }
        }
        old.cancelAndJoin()
        result.complete("provider")
        assertEquals("provider", preparation.await(relay = true) { error("duplicate warm-up") })
        assertEquals(null, preparation.await(relay = true) { error("cooldown lost") })
    }

    @Test fun expiredPlayPreparationDoesNotBlockAFreshRelayRequest() = runTest {
        var now = 500L
        val preparation = IntegrityPreparation<String> { now }
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            preparation.await(relay = true) { CompletableDeferred<String>() }
        }
        old.cancelAndJoin()
        now += 60_000L
        val fresh = withTimeout(1_000L) {
            preparation.await(relay = true) { CompletableDeferred("fresh") }
        }
        assertEquals("fresh", fresh)
    }

    @Test fun serverRejectionPermitsOneImmediateProviderRefreshButNotALoop() = runTest {
        var now = 700L
        val p = IntegrityPreparation<String> { now }
        assertEquals("first", p.await(true) { CompletableDeferred("first") })
        p.afterRejection()
        assertEquals("fresh", p.await(true) { CompletableDeferred("fresh") })
        p.afterRejection()
        assertEquals(null, p.await(true) { error("warm-up loop") })
        now += 15_000L
        assertEquals("later", p.await(true) { CompletableDeferred("later") })
    }

    @Test fun userCanRestartAfterRepairWithoutExceedingFiveWarmupsPerMinute() = runTest {
        var now = 700L
        val p = IntegrityPreparation<String> { now }
        repeat(5) {
            assertEquals("fresh", p.await(true) { CompletableDeferred("fresh") })
            p.afterRejection()
            p.reset() // Simulate completion of a user-driven Play dialog.
        }
        assertEquals(null, p.await(true) { error("Play preparation budget exceeded") })
        now += 60_001L
        assertEquals("ok", p.await(true) { CompletableDeferred("ok") })
    }

    @Test fun repairIsOneUseAndAnOldTimeoutCannotRemoveANewerOffer() {
        var now = 500L
        val repair = PlayRepair<Any> { now }
        val old = repair.offer(Any())
        val new = Any()
        repair.offer(new)
        repair.expire(old)
        assertEquals(true, repair.available.value)
        assertEquals(new, repair.take())
        assertEquals(false, repair.available.value)
        assertEquals(null, repair.take())
        val last = repair.offer(Any())
        repair.expire(last)
        assertEquals(null, repair.take())
        val issuedAt = now
        now += 55_000L // A second preparation timed out after the original denial.
        repair.offer(Any(), issuedAt)
        now += 35_000L
        assertEquals(null, repair.take()) // Expired even if the main looper has not run.
        assertEquals(false, repair.available.value)
    }

    @Test fun billingStillThrottlesAfterCancelledPreparation() = runTest {
        val preparation = IntegrityPreparation<String> { 500L }
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            preparation.await(relay = false) { CompletableDeferred<String>() }
        }
        old.cancelAndJoin()
        assertEquals(null, preparation.await(relay = false) { error("cooldown lost") })
    }

    @Test fun relayRepeatsOnlyTransientIntegrityFailures() {
        val errors = StandardIntegrityErrorCode::class.java
        for (field in errors.fields.filter { it.type == Int::class.javaPrimitiveType }) {
            val expected = field.name in setOf("NETWORK_ERROR", "GOOGLE_SERVER_UNAVAILABLE",
                "CLIENT_TRANSIENT_ERROR", "INTEGRITY_TOKEN_PROVIDER_INVALID")
            assertEquals(field.name, expected, retryableIntegrityFailure(field.getInt(null)))
        }
        assertEquals(false, retryableIntegrityFailure(Int.MAX_VALUE))
    }

    @Test fun requestHashMatchesServerVectors() {
        val body = """{"productId":"remove_ads","purchaseToken":"Token_1234567890"}""".toByteArray(Charsets.UTF_8)
        assertEquals("5dc10413933372f58ee7591b602bb07ea2a9bf05923bf11a70336e307b39253a",
            billingRequestHash("GET", byteArrayOf()))
        assertEquals("92db4bf7048158201a89a2b34ca6a54eec3663c59569dae12225e0df1673f0aa",
            billingRequestHash("POST", body))
        assertNotEquals(billingRequestHash("POST", body), billingRequestHash("POST", body + byteArrayOf(32)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun unsupportedMethodIsRejected() {
        billingRequestHash("DELETE", byteArrayOf())
    }
}
