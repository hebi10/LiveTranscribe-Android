package com.charles.livecaptionn.monetization

import android.content.Context
import android.os.SystemClock
import com.charles.livecaptionn.BuildConfig
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.StandardIntegrityManager
import com.google.android.play.core.integrity.StandardIntegrityException
import com.google.android.play.core.integrity.model.StandardIntegrityErrorCode
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Separate instances for billing and caption access. Only a domain-separated hash enters Play. */
internal class BillingIntegrityProof(context: Context) {
    private val manager by lazy { IntegrityManagerFactory.createStandard(context) }
    private val mutex = Mutex()
    private var provider: StandardIntegrityManager.StandardIntegrityTokenProvider? = null
    private val preparation = IntegrityPreparation<StandardIntegrityManager.StandardIntegrityTokenProvider>()

    suspend fun tokenFor(method: String, body: ByteArray): String? {
        if (BuildConfig.DEBUG) return null
        return tokenForHash(billingRequestHash(method, body), relay = false)
    }

    suspend fun relayTokenFor(requestHash: String): String? = tokenForHash(requestHash, relay = true)

    private suspend fun tokenForHash(requestHash: String, relay: Boolean): String? {
        if (BuildConfig.PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER <= 0L) return null
        return mutex.withLock {
            try {
                withTimeoutOrNull(INTEGRITY_TIMEOUT_MS) {
                    val current = provider ?: preparation.await(relay, ::prepare)?.also { provider = it }
                        ?: return@withTimeoutOrNull null
                    request(current, requestHash)
                        .takeIf { it.length in 32..16_384 && it.all { ch -> ch in '!'..'~' } }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (relay && failure is StandardIntegrityException &&
                    retryableIntegrityFailure(failure.errorCode)) {
                    // Network handover must not look like a failed app check. Reuse a valid
                    // provider, with re-preparation limited by the capture retry budget.
                    if (failure.errorCode == StandardIntegrityErrorCode.INTEGRITY_TOKEN_PROVIDER_INVALID) {
                        provider = null
                    }
                    if (provider == null) preparation.reset()
                    throw IOException()
                }
                provider = null
                null
            }
        }
    }

    private fun prepare(): Deferred<StandardIntegrityManager.StandardIntegrityTokenProvider> =
        CompletableDeferred<StandardIntegrityManager.StandardIntegrityTokenProvider>().also { result ->
            manager.prepareIntegrityToken(
                StandardIntegrityManager.PrepareIntegrityTokenRequest.builder()
                    .setCloudProjectNumber(BuildConfig.PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER)
                    .build()
            ).addOnSuccessListener { result.complete(it) }
                .addOnFailureListener { result.completeExceptionally(it) }
                .addOnCanceledListener { result.cancel() }
        }

    private suspend fun request(
        current: StandardIntegrityManager.StandardIntegrityTokenProvider,
        hash: String
    ): String = suspendCancellableCoroutine { continuation ->
        current.request(
            StandardIntegrityManager.StandardIntegrityTokenRequest.builder()
                .setRequestHash(hash).build()
        ).addOnSuccessListener { if (continuation.isActive) continuation.resume(it.token()) }
            .addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
            .addOnCanceledListener { continuation.cancel() }
    }
}

internal const val INTEGRITY_TIMEOUT_MS = 55_000L

/** Serialized by BillingIntegrityProof's mutex. */
internal class IntegrityPreparation<T : Any>(private val nowMs: () -> Long = SystemClock::elapsedRealtime) {
    private var lastPrepareAt: Long? = null
    private var pending: Deferred<T>? = null

    suspend fun await(relay: Boolean, start: () -> Deferred<T>): T? {
        val now = nowMs()
        val age = lastPrepareAt?.let { now - it } ?: Long.MAX_VALUE
        // Play keeps preparing after a scroll or pause. Retain only that operation,
        // never a request hash, token or the cancelled caller's continuation.
        val active = pending?.takeIf { relay && age < INTEGRITY_TIMEOUT_MS } ?: run {
            if (age < 15_000L) return null
            pending = null
            lastPrepareAt = now
            start().also { if (relay) pending = it }
        }
        try {
            return active.await().also { pending = null }
        } catch (cancelled: CancellationException) {
            if (relay && currentCoroutineContext().isActive) reset()
            throw cancelled
        } catch (failure: Exception) {
            pending = null
            throw failure
        }
    }

    fun reset() {
        lastPrepareAt = null
        pending = null
    }
}

internal fun retryableIntegrityFailure(code: Int): Boolean = when (code) {
    StandardIntegrityErrorCode.NETWORK_ERROR,
    StandardIntegrityErrorCode.GOOGLE_SERVER_UNAVAILABLE,
    StandardIntegrityErrorCode.CLIENT_TRANSIENT_ERROR,
    StandardIntegrityErrorCode.INTEGRITY_TOKEN_PROVIDER_INVALID -> true
    else -> false
}

internal fun billingRequestHash(method: String, body: ByteArray): String {
    require(method == "GET" || method == "POST")
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("livetranscribe-billing-v1\n$method\n/verify\n".toByteArray(Charsets.UTF_8))
    digest.update(body)
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
