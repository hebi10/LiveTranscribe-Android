package com.charles.livecaptionn.speech

import java.io.ByteArrayOutputStream
import kotlin.math.abs

internal data class SpeechAudioWindow(val id: Long, val pcm: ByteArray, val isFinal: Boolean)

/** Mutually exclusive debug measurements. Do not persist an experiment as a user preference. */
internal enum class OfflineSpeechTiming(val silenceMillis: Int, private val minimumPreviewMillis: Int) {
    BASELINE(1_000, 2_000),
    SHORT_PAUSE(800, 2_000),
    FEWER_PREVIEWS(1_000, 4_000);

    fun previewMillis(decodeMillis: Long): Int = when {
        decodeMillis > 4_000 -> 8_000
        decodeMillis > 1_500 -> 4_000
        else -> minimumPreviewMillis
    }

    companion object {
        fun select(debugOffline: Boolean, candidate: String?): OfflineSpeechTiming =
            if (debugOffline) entries.firstOrNull { it.name == candidate } ?: BASELINE else BASELINE
    }
}

internal class SpeechPcmSegmenter(timing: OfflineSpeechTiming = OfflineSpeechTiming.BASELINE) {
    private val silenceBytes = timing.silenceMillis * PCM_BYTES_PER_SECOND / 1_000
    private val audio = ByteArrayOutputStream(MAX_BYTES)
    private var leadingSilence = ByteArray(0)
    private var voicedBytes = 0
    private var shortAnswerBytes = 0
    private var silentBytes = 0
    private var continuingSpeech = false
    private var finished = false
    private var windowId = 0L
    private var previewAnchorBytes = 0
    private var lastPreviewVoicedBytes = 0

    fun feed(pcm: ByteArray, length: Int = pcm.size, speechDetected: Boolean? = null): List<ByteArray> =
        feedSegments(pcm, length, speechDetected).map { it.pcm }

    fun feedSegments(pcm: ByteArray, length: Int = pcm.size, speechDetected: Boolean? = null): List<SpeechAudioWindow> {
        if (finished) return emptyList()
        require(length in 0..pcm.size && length % 2 == 0)
        if (length == 0) return emptyList()
        // Trust a positive speech detector for quiet voices, but never decode digital silence.
        val amplitude = if (speechDetected == false) 0 else averageAmplitude(pcm, length)
        val voiced = when (speechDetected) {
            true -> amplitude > 0
            false -> false
            null -> amplitude >= MIN_AMPLITUDE
        }
        val outputs = mutableListOf<SpeechAudioWindow>()
        var offset = 0
        while (offset < length) {
            if (audio.size() == 0) {
                if (!voiced && !continuingSpeech) {
                    retainLeadingSilence(pcm, offset, length - offset)
                    break
                }
                audio.write(leadingSilence)
                leadingSilence = ByteArray(0)
            }
            val count = minOf(length - offset, MAX_BYTES - audio.size(),
                if (voiced) MAX_BYTES else silenceBytes - silentBytes)
            audio.write(pcm, offset, count)
            offset += count
            // A very short standalone reply needs consecutive VAD-positive reads
            // at normal amplitude. One click or several isolated bursts do not qualify.
            if (shortAnswerBytes < SHORT_ANSWER_BYTES) {
                shortAnswerBytes = if (speechDetected == true && amplitude >= MIN_AMPLITUDE)
                    shortAnswerBytes + minOf(count, PCM_BYTES_PER_SECOND / 10) else 0
            }
            if (voiced) {
                voicedBytes += count
                silentBytes = 0
            } else {
                silentBytes += count
            }
            if (audio.size() == MAX_BYTES || silentBytes == silenceBytes) {
                drain(continueUtterance = silentBytes < silenceBytes)?.let(outputs::add)
            }
        }
        return outputs
    }

    fun previewSegment(
        minNewBytes: Int = PREVIEW_BYTES,
        minFinalLeadMillis: Long = 0L,
        confirmWindowId: Long? = null
    ): SpeechAudioWindow? {
        require(minNewBytes > 0)
        require(minFinalLeadMillis >= 0L)
        if (finished || voicedBytes <= lastPreviewVoicedBytes) return null
        // Only advance the second check after 1 s of new speech. Keep the next one at 6 s
        // so an 8 s window still contains at most three previews and one final.
        val confirmEarly = confirmWindowId == windowId && previewAnchorBytes == PREVIEW_BYTES &&
            minNewBytes == PREVIEW_BYTES && silentBytes == 0 &&
            voicedBytes - lastPreviewVoicedBytes >= PCM_BYTES_PER_SECOND
        if (!confirmEarly && audio.size() - previewAnchorBytes < minNewBytes) return null
        val bytesBeforeFinal = minOf(MAX_BYTES - audio.size(), silenceBytes - silentBytes)
        if (bytesBeforeFinal.toLong() * 1_000 / PCM_BYTES_PER_SECOND < minFinalLeadMillis) return null
        previewAnchorBytes = if (confirmEarly) maxOf(audio.size(), 2 * PREVIEW_BYTES) else audio.size()
        lastPreviewVoicedBytes = voicedBytes
        return SpeechAudioWindow(windowId, audio.toByteArray(), isFinal = false)
    }

    fun pauseBoundary(): ByteArray? = pauseBoundarySegment()?.pcm

    fun pauseBoundarySegment(): SpeechAudioWindow? {
        if (finished) return null
        return drain().also { leadingSilence = ByteArray(0) }
    }

    fun finish(): ByteArray? = finishSegment()?.pcm

    fun finishSegment(): SpeechAudioWindow? {
        if (finished) return null
        finished = true
        return drain().also { leadingSilence = ByteArray(0) }
    }

    private fun drain(continueUtterance: Boolean = false): SpeechAudioWindow? {
        val qualifiedSpeech = voicedBytes >= MIN_SPEECH_BYTES || shortAnswerBytes >= SHORT_ANSWER_BYTES ||
            (continuingSpeech && voicedBytes > 0)
        val result = if (qualifiedSpeech) SpeechAudioWindow(windowId, audio.toByteArray(), isFinal = true) else null
        // A duration split continues the same utterance, including a short voiced
        // tail. Silence/pause/stop ends that eligibility for independent sounds.
        continuingSpeech = continueUtterance && (continuingSpeech || qualifiedSpeech)
        audio.reset()
        windowId++
        previewAnchorBytes = 0
        lastPreviewVoicedBytes = 0
        voicedBytes = 0
        shortAnswerBytes = 0
        if (!continueUtterance) silentBytes = 0
        return result
    }

    private fun retainLeadingSilence(pcm: ByteArray, offset: Int, length: Int) {
        val nextSize = minOf(LEADING_BYTES, leadingSilence.size + length)
        val next = ByteArray(nextSize)
        val incoming = minOf(length, nextSize)
        val old = nextSize - incoming
        if (old > 0) leadingSilence.copyInto(next, 0, leadingSilence.size - old)
        pcm.copyInto(next, old, offset + length - incoming, offset + length)
        leadingSilence = next
    }

    private fun averageAmplitude(pcm: ByteArray, length: Int): Int {
        var sum = 0L
        for (index in 0 until length step 2) {
            val sample = (pcm[index + 1].toInt() shl 8) or (pcm[index].toInt() and 255)
            sum += abs(sample)
        }
        return (sum / (length / 2)).toInt()
    }

    private companion object {
        const val PCM_BYTES_PER_SECOND = 16_000 * 2
        const val MAX_BYTES = PCM_BYTES_PER_SECOND * 8
        const val LEADING_BYTES = 16000
        const val MIN_SPEECH_BYTES = 8000
        const val SHORT_ANSWER_BYTES = PCM_BYTES_PER_SECOND / 5
        const val MIN_AMPLITUDE = 120
        const val PREVIEW_BYTES = 64000
    }
}
