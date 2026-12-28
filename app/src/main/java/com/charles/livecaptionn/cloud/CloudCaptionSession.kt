package com.charles.livecaptionn.cloud

enum class CloudCaptionTask {
    TRANSLATE,
    TRANSCRIBE,
}

sealed interface CloudCaptionEvent {
    data object Ready : CloudCaptionEvent
    data class Committed(val id: String) : CloudCaptionEvent
    data class Delta(val text: String, val id: String?, val elapsedMs: Long? = null) : CloudCaptionEvent
    data class Final(val text: String, val id: String) : CloudCaptionEvent
    data object Closed : CloudCaptionEvent
    data class Error(val code: String) : CloudCaptionEvent
}

interface CloudCaptionSession {
    /** First terminal error, also available before an in-flight failure callback is delivered. */
    val failureCode: String? get() = null

    /** Starts a single connection attempt. Audio is accepted only after Ready. */
    fun start(): Boolean

    /** Copies complete 16 kHz PCM16-LE mono samples into the bounded transport queue. */
    fun offerPcm(bytes: ByteArray, length: Int = bytes.size): Boolean

    /** Stops accepting audio immediately and waits for the bounded final drain. */
    suspend fun finish(): Boolean

    /** Stops the link immediately and discards pending work without requesting a final. */
    fun abort()
}
