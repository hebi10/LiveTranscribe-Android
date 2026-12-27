package com.charles.livecaptionn.monetization

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.charles.livecaptionn.BuildConfig
import com.charles.livecaptionn.cloud.RelayProof
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.StandardIntegrityException
import com.google.android.play.core.integrity.StandardIntegrityManager
import com.google.android.play.core.integrity.StandardIntegrityManager.StandardIntegrityDialogRequest
import com.google.android.play.core.integrity.StandardIntegrityManager.StandardIntegrityToken
import com.google.android.play.core.integrity.model.IntegrityDialogResponseCode
import com.google.android.play.core.integrity.model.IntegrityDialogTypeCode
import com.google.android.play.core.integrity.model.StandardIntegrityErrorCode
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Separate instances for billing and caption access. Only a domain-separated hash enters Play. */
internal class BillingIntegrityProof(context: Context) {
    private val manager by lazy { IntegrityManagerFactory.createStandard(context) }
    private val mutex = Mutex()
    private var provider: StandardIntegrityManager.StandardIntegrityTokenProvider? = null
    private val preparation = IntegrityPreparation<StandardIntegrityManager.StandardIntegrityTokenProvider>()

    suspend fun tokenFor(method: String, body: ByteArray): String? {
        if (BuildConfig.DEBUG) return null
        return tokenForHash(billingRequestHash(method, body), relay = false)?.token()
    }

    private val repair = PlayRepair<StandardIntegrityToken>()
    private val repaired = java.util.concurrent.atomic.AtomicBoolean()

    val canRepair get() = repair.available

    suspend fun relayTokenFor(requestHash: String): RelayProof? {
        repair.take()
        val result = tokenForHash(requestHash, relay = true) ?: return null
        val issuedAt = SystemClock.elapsedRealtime()
        return RelayProof(result.token()) { offerRepair ->
            mutex.withLock {
                // Play can cache part of a verdict in its provider. A rejected ticket must
                // never leave this provider installed for all future caption attempts.
                provider = null
                preparation.afterRejection()
                val remaining = issuedAt + REPAIR_LIFETIME_MS - SystemClock.elapsedRealtime()
                if (offerRepair && remaining > 0L) {
                    val generation = repair.offer(result, issuedAt)
                    Handler(Looper.getMainLooper()).postDelayed({ repair.expire(generation) }, remaining)
                }
            }
        }
    }

    fun repairWithPlay(activity: Activity, onResult: (Boolean) -> Unit) {
        val response = repair.take() ?: return onResult(false)
        try {
            val dialog = StandardIntegrityDialogRequest.builder()
                .setActivity(activity)
                .setTypeCode(IntegrityDialogTypeCode.GET_INTEGRITY)
                .setStandardIntegrityResponse(StandardIntegrityDialogRequest.StandardIntegrityResponse.TokenResponse(response))
                .build()
            manager.showDialog(dialog).addOnCompleteListener {
                val completed = it.isSuccessful && it.result == IntegrityDialogResponseCode.DIALOG_SUCCESSFUL
                if (completed) repaired.set(true)
                if (!activity.isDestroyed && !activity.isFinishing) onResult(completed)
            }
        } catch (_: RuntimeException) {
            onResult(false)
        }
    }

    private suspend fun tokenForHash(requestHash: String, relay: Boolean): StandardIntegrityToken? {
        if (BuildConfig.PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER <= 0L) return null
        return mutex.withLock {
            try {
                awaitIntegrityRequest(relay) {
                    if (relay && repaired.getAndSet(false)) {
                        provider = null
                        preparation.reset()
                    }
                    val current = provider ?: preparation.await(relay, ::prepare)?.also { provider = it }
                        ?: if (relay) throw IOException("Play preparation is temporarily throttled")
                        else return@awaitIntegrityRequest null
                    request(current, requestHash)
                        .takeIf { result ->
                            val value = result.token()
                            value.length in 32..16_384 && value.all { ch -> ch in '!'..'~' }
                        }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (temporary: IOException) {
                if (relay) throw temporary
                provider = null
                null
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
private const val REPAIR_LIFETIME_MS = 90_000L

/** A slow SDK request is recoverable. A completed null result is still a refusal. */
internal suspend fun <T> awaitIntegrityRequest(relay: Boolean, request: suspend () -> T): T? {
    val result = withTimeoutOrNull(INTEGRITY_TIMEOUT_MS) { Result.success(request()) }
    if (result == null && relay) throw IOException("Play request timed out")
    return result?.getOrNull()
}

/** The Play SDK needs the rejected response to show its own repair UI. One use, RAM only.
 * Expiry tasks hold only a generation number, never the response or an Activity. */
internal class PlayRepair<T : Any>(private val nowMs: () -> Long = SystemClock::elapsedRealtime) {
    private var expiresAt = 0L
    private var response: T? = null
    private var generation = 0L
    private val ready = MutableStateFlow(false)
    val available = ready.asStateFlow()

    @Synchronized fun offer(value: T, issuedAt: Long = nowMs()): Long {
        response = value
        expiresAt = issuedAt + REPAIR_LIFETIME_MS
        generation++
        ready.value = true
        return generation
    }

    @Synchronized fun take(): T? = response?.takeIf { nowMs() < expiresAt }.also {
        response = null
        ready.value = false
    }

    @Synchronized fun expire(id: Long) {
        if (id == generation) take()
    }
}

/** Serialized by BillingIntegrityProof's mutex. */
internal class IntegrityPreparation<T : Any>(private val nowMs: () -> Long = SystemClock::elapsedRealtime) {
    private var lastPrepareAt: Long? = null
    private var pending: Deferred<T>? = null
    private var lastRefresh: Long? = null
    private val relayStarts = ArrayDeque<Long>(5)

    fun afterRejection() {
        val now = nowMs()
        // At most one extra warm-up per minute in addition to the 15 s cadence.
        if (lastRefresh?.let { now - it < 60_000L } == true) return
        lastRefresh = now
        reset()
    }

    suspend fun await(relay: Boolean, start: () -> Deferred<T>): T? {
        val now = nowMs()
        val age = lastPrepareAt?.let { now - it } ?: Long.MAX_VALUE
        // Play keeps preparing after a scroll or pause. Retain only that operation,
        // never a request hash, token or the cancelled caller's continuation.
        val active = pending?.takeIf { relay && age < INTEGRITY_TIMEOUT_MS } ?: run {
            if (age < 15_000L) return null
            if (relay) {
                // Count all starts, including manual repairs and invalid-provider recovery.
                while (relayStarts.isNotEmpty() && now - relayStarts.first() >= 60_000L) relayStarts.removeFirst()
                if (relayStarts.size >= 5) return null
                relayStarts.addLast(now)
            }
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
