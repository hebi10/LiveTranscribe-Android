package com.charles.livecaptionn.speech

internal enum class AudioDecision { HOLD, SEND, PAUSE }

/** Match the relay's digital-silence boundary, including sparse, very quiet samples. */
internal fun hasAudioSamples(pcm: ByteArray, size: Int): Boolean =
    (0 until size).any { pcm[it] != 0.toByte() }

/** A fresh link holds leading digital silence. Short gaps after speech still reach the recognizer. */
internal class MeteredAudio(private val autoPause: Boolean = true) {
    private var started = false
    private var silentSince: Long? = null

    fun read(pcm: ByteArray, size: Int, now: Long): AudioDecision {
        if (hasAudioSamples(pcm, size)) {
            started = true
            silentSince = null
            return AudioDecision.SEND
        }
        val since = silentSince ?: now.also { silentSince = it }
        return when {
            autoPause && now - since >= 10_000L -> AudioDecision.PAUSE
            !started || size == 0 -> AudioDecision.HOLD
            else -> AudioDecision.SEND
        }
    }

    fun reset() {
        started = false
        silentSince = null
    }
}
