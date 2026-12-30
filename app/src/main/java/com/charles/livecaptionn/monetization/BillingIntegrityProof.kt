package com.charles.livecaptionn.monetization

import android.content.Context
import android.os.SystemClock
import com.charles.livecaptionn.BuildConfig
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.StandardIntegrityManager
import com.google.android.play.core.integrity.StandardIntegrityManager.StandardIntegrityToken
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal class BillingIntegrityProof(context: Context) {
    private val manager by lazy { IntegrityManagerFactory.createStandard(context) }
    private val mutex = Mutex()
    private var provider: StandardIntegrityManager.StandardIntegrityTokenProvider? = null
    private val preparation = IntegrityPreparation<StandardIntegrityManager.StandardIntegrityTokenProvider>()

    suspend fun tokenFor(method: String, body: ByteArray): String? {
        if (BuildConfig.DEBUG) return null
        return tokenForHash(billingRequestHash(method, body))?.token()
    }

    private suspend fun tokenForHash(requestHash: String): StandardIntegrityToken? {
        if (BuildConfig.PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER <= 0L) return null
        return mutex.withLock {
            try {
                awaitIntegrityRequest {
                    val current = provider ?: preparation.await(::prepare)?.also { provider = it }
                        ?: return@awaitIntegrityRequest null
                    request(current, requestHash)
                        .takeIf { result ->
                            val value = result.token()
                            value.length in 32..16_384 && value.all { ch -> ch in '!'..'~' }
                        }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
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
    ): StandardIntegrityToken = suspendCancellableCoroutine { continuation ->
        current.request(
            StandardIntegrityManager.StandardIntegrityTokenRequest.builder()
                .setRequestHash(hash).build()
        ).addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
            .addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
            .addOnCanceledListener { continuation.cancel() }
    }
}

internal const val INTEGRITY_TIMEOUT_MS = 55_000L
/** A slow SDK request is recoverable. A completed null result is still a refusal. */
internal suspend fun <T> awaitIntegrityRequest(request: suspend () -> T): T? {
    val result = withTimeoutOrNull(INTEGRITY_TIMEOUT_MS) { Result.success(request()) }
    return result?.getOrNull()
}

/** Serialized by BillingIntegrityProof's mutex. */
internal class IntegrityPreparation<T : Any>(private val nowMs: () -> Long = SystemClock::elapsedRealtime) {
    private var lastPrepareAt: Long? = null
    suspend fun await(start: () -> Deferred<T>): T? {
        val now = nowMs()
        val age = lastPrepareAt?.let { now - it } ?: Long.MAX_VALUE
        if (age < 15_000L) return null
        lastPrepareAt = now
        return start().await()
    }
}

internal fun billingRequestHash(method: String, body: ByteArray): String {
    require(method == "GET" || method == "POST")
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("livetranscribe-billing-v1\n$method\n/verify\n".toByteArray(Charsets.UTF_8))
    digest.update(body)
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
