package com.charles.livecaptionn.monetization

import com.google.android.play.core.integrity.model.StandardIntegrityErrorCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BillingIntegrityHashTest {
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
