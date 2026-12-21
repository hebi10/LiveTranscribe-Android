package com.charles.livecaptionn.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.ArrayDeque

internal const val DEFAULT_PARTIAL_INTERVAL_MILLIS = 300L

/**
 * Keeps at most [maxPendingFinals] waiting finals, in addition to the active translation.
 * Overflow replaces the oldest waiting final and reports it synchronously via [onFinalDropped]
 * after releasing the queue lock. During live capture an aged backlog can also
 * yield to a fresh final. Retained finals stay in submission order.
 */
internal class CaptionTranslationQueue<T : Any>(
    scope: CoroutineScope,
    private val partialIntervalMillis: Long = DEFAULT_PARTIAL_INTERVAL_MILLIS,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val maxPendingFinals: Int = 2,
    private val isCaptureLive: () -> Boolean = { false },
    private val onFinalDropped: (T) -> Unit = {},
    private val translate: suspend (T) -> Unit
) {
    private val lock = Any()
    private class Pending<T>(val value: T, val queuedAt: Long)
    private val finals = ArrayDeque<Pending<T>>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private var partial: T? = null
    private var accepting = true
    private val worker: Job

    val pendingFinalCount: Int get() = synchronized(lock) { finals.size }

    init {
        require(partialIntervalMillis >= 0)
        require(maxPendingFinals > 0)
        worker = scope.launch {
            var nextPartialAt = nowMs() + partialIntervalMillis
            while (true) {
                coroutineContext.ensureActive()
                var superseded = false
                val final = synchronized(lock) {
                    if (!accepting && finals.isEmpty()) return@launch
                    // Don't discard a lone sentence, two old neighbours, or the stop drain.
                    if (accepting && finals.size > 1 && isCaptureLive()) {
                        val now = nowMs()
                        superseded = now - finals.first.queuedAt >= 5_000 &&
                            now - finals.last.queuedAt <= 2_000
                    }
                    finals.pollFirst()
                }
                if (final != null) {
                    coroutineContext.ensureActive()
                    if (superseded) onFinalDropped(final.value) else translate(final.value)
                    continue
                }
                val hasPartial = synchronized(lock) { partial != null }
                val remaining = (nextPartialAt - nowMs()).coerceAtLeast(0)
                if (hasPartial && remaining == 0L) {
                    val snapshot = synchronized(lock) {
                        if (!accepting || finals.isNotEmpty()) null
                        else partial.also { partial = null }
                    }
                    if (snapshot == null) continue
                    nextPartialAt = nowMs() + partialIntervalMillis
                    coroutineContext.ensureActive()
                    translate(snapshot)
                } else if (hasPartial) {
                    withTimeoutOrNull(remaining.coerceAtLeast(1)) { signal.receive() }
                } else {
                    signal.receive()
                    nextPartialAt = nowMs() + partialIntervalMillis
                }
            }
        }
        worker.invokeOnCompletion {
            releaseBufferedWork()
            signal.close()
        }
    }

    fun submitPartial(value: T): Boolean = synchronized(lock) {
        if (!accepting) return false
        partial = value
        signal.trySend(Unit)
        true
    }

    fun submitFinal(value: T): Boolean {
        val dropped = synchronized(lock) {
            if (!accepting) return false
            val oldest = if (finals.size >= maxPendingFinals) finals.removeFirst().value else null
            finals.addLast(Pending(value, nowMs()))
            partial = null
            signal.trySend(Unit)
            oldest
        }
        if (dropped != null) onFinalDropped(dropped)
        return true
    }

    // At most one active and two pending native requests, each bounded to 15 seconds.
    suspend fun finish(timeoutMillis: Long = 46_000): Boolean {
        synchronized(lock) { accepting = false; partial = null }
        signal.trySend(Unit)
        val drained = withTimeoutOrNull(timeoutMillis) {
            worker.join()
            !worker.isCancelled
        } ?: false
        if (!drained) {
            cancel()
            worker.join()
        }
        signal.close()
        return drained
    }

    fun cancel() {
        releaseBufferedWork()
        worker.cancel()
        signal.close()
    }

    private fun releaseBufferedWork() {
        synchronized(lock) { accepting = false; partial = null; finals.clear() }
    }
}
