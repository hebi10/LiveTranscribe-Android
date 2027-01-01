package com.charles.livecaptionn.speech

import com.charles.livecaptionn.settings.AudioSource
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

/** One capture coroutine owns both the recorder backlog and live reads. */
internal class CaptureAudioInput(
    val buffer: ByteArray,
    private val context: CoroutineContext,
    private val source: AudioSource,
    private val cloud: CloudSpeechPipeline,
    metered: Boolean,
    private val readAvailable: (ByteArray) -> Int,
    private val readLive: (ByteArray, Int) -> Int
) {
    private val gate = if (metered || source == AudioSource.SYSTEM) MeteredAudio(autoPause = metered) else null
    private var opening: ByteArray? = null
    private var offset = 0
    private var size = 0
    private class Batch(val readAt: Long, val end: Int)
    private val batches = ArrayDeque<Batch>()
    private var received = 0

    fun reset() {
        buffer.fill(0)
        gate?.reset()
        clearOpening()
    }

    suspend fun awaitReady(
        networkAvailable: () -> Boolean,
        captureAllowed: () -> Boolean,
        onRecovering: (String) -> Unit
    ): Boolean {
        reset()
        var ready = false
        try {
            if (!cloud.awaitReady(
                    networkAvailable, captureAllowed,
                    onRecovering = { reset(); onRecovering(it) },
                    onOpeningPlayback = if (source == AudioSource.SYSTEM) ::collectOpening else null
                )) return false
            // Microphone, pause/resume, offline starts and replacement links always start live.
            if (opening == null) {
                while (cloud.isReady && !discardPendingAudio()) context.ensureActive()
            }
            ready = cloud.isReady
            return ready
        } finally {
            if (!ready) reset()
        }
    }

    fun read(): Int {
        val requested = cloud.captureBytes(source)
        val audio = opening ?: return readLive(buffer, requested)
        val count = minOf(requested, size - offset)
        audio.copyInto(buffer, 0, offset, offset + count)
        offset += count
        if (offset == size) clearOpening()
        return if (count > 0) count else readLive(buffer, requested)
    }

    fun decision(size: Int, now: Long): AudioDecision =
        gate?.read(buffer, size, now) ?: AudioDecision.SEND

    fun discardPendingAudio(): Boolean {
        clearOpening()
        return drain(null)
    }

    // Keep only recent complete PCM16 samples in RAM. They go through the same silence,
    // permission, pause, send and frame-clock checks as live audio, never a separate upload.
    private fun collectOpening(now: Long) {
        val audio = opening ?: ByteArray(OPENING_MS * 32).also { opening = it }
        // A stalled recorder can yield far less than 600 ms of PCM in 600 ms of wall time.
        // Each batch records an absolute byte position, even when the front has been trimmed.
        // At the exact millisecond boundary the same batch can still contain the
        // first in-window sample. The byte cap below trims any excess precisely.
        while (batches.isNotEmpty() && now - batches.first().readAt > OPENING_MS) {
            trimTo(audio, received - batches.removeFirst().end)
        }
        val before = received
        val empty = drain { count ->
            trimTo(audio, audio.size - count)
            buffer.copyInto(audio, size, 0, count)
            size += count
            received += count
        }
        if (received > before) batches.addLast(Batch(now, received))
        // An unusually deep native backlog may contain stale samples. Fall back to live input.
        if (!empty) clearOpening()
    }

    private fun trimTo(audio: ByteArray, keep: Int) {
        if (size <= keep) return
        audio.copyInto(audio, 0, size - keep, size)
        audio.fill(0, keep, size)
        size = keep
    }

    private fun clearOpening() {
        opening?.fill(0)
        opening = null
        offset = 0
        size = 0
        received = 0
        batches.clear()
    }

    private fun drain(accept: ((Int) -> Unit)?): Boolean {
        repeat(32) {
            context.ensureActive()
            val read = readAvailable(buffer)
            context.ensureActive()
            if (read < 0 || read % 2 != 0) throw IllegalStateException("대기 오디오를 읽지 못했습니다 ($read). 다시 시작해 주세요.")
            if (read == 0) return true
            accept?.invoke(read)
            buffer.fill(0, 0, read)
        }
        return false
    }

    private companion object {
        // 600 ms of 16 kHz mono PCM16 stays below both the 64 kB socket and relay burst limits.
        const val OPENING_MS = 600
    }
}
