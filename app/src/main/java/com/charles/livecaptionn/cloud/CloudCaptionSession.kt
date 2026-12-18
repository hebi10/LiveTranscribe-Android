package com.charles.livecaptionn.cloud

enum class CloudCaptionTask {
    TRANSLATE,
    TRANSCRIBE,
}

sealed interface CloudCaptionEvent {
    data object Ready : CloudCaptionEvent
    data class Delta(val text: String, val id: String?) : CloudCaptionEvent
    data class Final(val text: String, val id: String) : CloudCaptionEvent
    data class Caption(val id: String, val original: String, val text: String, val final: Boolean) : CloudCaptionEvent
    data class Balance(val remainingMs: Long) : CloudCaptionEvent
    data object Closed : CloudCaptionEvent
    data class Error(val code: String) : CloudCaptionEvent
}

interface CloudCaptionSession {
    /** Starts a single connection attempt. Audio is accepted only after Ready. */
    fun start(): Boolean

    /** Copies complete 16 kHz PCM16-LE mono samples into the bounded transport queue. */
    fun offerPcm(bytes: ByteArray, length: Int = bytes.size): Boolean

    /** Stops accepting audio immediately and waits for the bounded final drain. */
    suspend fun finish(): Boolean

    /** Stops the link immediately and discards pending work without requesting a final. */
    fun abort()
}
