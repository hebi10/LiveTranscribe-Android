package com.charles.livecaptionn.speech

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import androidx.core.content.ContextCompat
import com.charles.livecaptionn.settings.AudioSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Captures 16 kHz PCM only after consent. Drop stale audio when a new connection starts. */
internal class StreamingSttEngine(
    private val context: Context,
    private val audioSource: AudioSource,
    private val mediaProjection: MediaProjection?,
    private val languageCode: String,
    private val scope: CoroutineScope,
    private val onError: (String?) -> Unit = {},
    private val onHint: (String?) -> Unit = {},
    private val cloud: CloudSpeechPipeline
) : SpeechEngine {

    private val statusMutable = MutableStateFlow(RecognitionStatus.IDLE)
    val status: StateFlow<RecognitionStatus> = statusMutable

    private val lifecycle = CaptureLifecycle(scope, Dispatchers.IO)
    private val signals = CaptureSignalState(onError, { statusMutable.value = it }, onHint)
    private val projectionStopped = AtomicBoolean(false)

    override fun start() {
        lifecycle.start { owner ->
            signals.begin()
            runCapture(owner)
        }
    }

    override suspend fun stop() {
        preventCloudInput()
        lifecycle.stop { withContext(Dispatchers.IO) { stopMediaProjection() } }
        val drained = cloud.finish()
        signals.stopped()?.let { throw IllegalStateException(it) }
        check(drained) { "서버에서 마지막 음성 구간의 처리를 완료하지 못했습니다." }
    }

    fun preventCloudInput() {
        cloud.endInput()
    }

    fun abortCloud() {
        cloud.abort()
    }

    override fun pause() {
        if (!lifecycle.isRunning) return
        cloud.pause()
        signals.pause()
    }

    override fun resume() {
        if (!lifecycle.isRunning) return
        cloud.resume()
        signals.resume(listening = false)
    }

    private fun stopMediaProjection() {
        val projection = mediaProjection ?: return
        if (projectionStopped.compareAndSet(false, true)) {
            try { projection.stop() } catch (_: RuntimeException) { }
        }
    }

    private suspend fun runCapture(owner: CaptureLifecycle.Owner) {
        var record: AudioRecord? = null
        try {
            val sourceMode = languageCode.lowercase(java.util.Locale.ROOT).substringBefore('-')
            check(sourceMode in setOf("auto", "en", "ja")) {
                "지원하지 않는 음성 인식 모드입니다. 자동 감지·영어·일본어 중에서 선택해 주세요."
            }
            currentCoroutineContext().ensureActive()
            val localRecord = buildAudioRecord()
                ?: throw IllegalStateException("오디오 캡처를 준비하지 못했습니다. 권한과 오디오 소스를 확인해 주세요.")
            record = localRecord
            currentCoroutineContext().ensureActive()
            check(localRecord.state == AudioRecord.STATE_INITIALIZED) {
                "오디오 캡처를 초기화하지 못했습니다. 오디오 소스를 확인해 주세요."
            }
            owner.setInterrupt { try { localRecord.stop() } catch (_: Throwable) {} }
            val captureContext = currentCoroutineContext()
            var resumeGenerationAtStart = signals.resumeGeneration
            val started = signals.startWhenResumed {
                owner.whenActive {
                    captureContext.ensureActive()
                    resumeGenerationAtStart = signals.resumeGeneration
                    localRecord.startRecording()
                }
            }
            if (!started) return
            currentCoroutineContext().ensureActive()
            check(localRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "오디오 캡처를 시작하지 못했습니다. 다시 시작해 주세요."
            }
            captureLoop(localRecord, resumeGenerationAtStart)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            // AudioRecord.stop can make an in-flight blocking read fail during shutdown.
            currentCoroutineContext().ensureActive()
            abortCloud()
            val defaultMessage = "오디오 캡처에 실패했습니다. 다시 시작해 주세요."
            signals.fail(defaultMessage)
        } finally {
            owner.clearInterrupt()
            try { record?.stop() } catch (_: Throwable) {}
            try { record?.release() } catch (_: Throwable) {}
            stopMediaProjection()
        }
    }

    private suspend fun captureLoop(
        record: AudioRecord,
        resumeGenerationAtStart: Long
    ) {
        val buffer = ByteArray(CHUNK_BYTES)
        val playbackSignal = if (audioSource == AudioSource.SYSTEM) PlaybackSignalWatchdog { missing ->
            signals.hint(NO_CAPTURABLE_AUDIO_MESSAGE.takeIf { missing })
        } else null
        val audioBoundary = CaptureAudioBoundary(signals, resumeGenerationAtStart) {
            playbackSignal?.reset()
        }
        val captureContext = currentCoroutineContext()

        while (currentCoroutineContext().isActive) {
            signals.fatalError?.let { throw IllegalStateException(it) }
            if (!audioBoundary.prepareRead {
                    discardPendingAudio(record, buffer, captureContext)
                }) {
                delay(if (signals.paused) 120 else 10)
                continue
            }

            if (!cloud.isReady) {
                signals.connecting()
                if (!cloud.awaitReady()) {
                    delay(20)
                    continue
                }
                // The recorder may have buffered sound while the remote session was opening.
                while (!discardPendingAudio(record, buffer, captureContext)) {
                    if (signals.paused || !cloud.isReady) break
                }
                if (!audioBoundary.acceptRead() || !cloud.isReady) continue
                playbackSignal?.reset()
                signals.ready(listening = false)
            }

            val read = record.read(buffer, 0, buffer.size)
            currentCoroutineContext().ensureActive()
            signals.fatalError?.let { throw IllegalStateException(it) }
            if (read < 0) {
                throw IllegalStateException("오디오 읽기에 실패했습니다 ($read). 오디오 소스를 확인하고 다시 시작해 주세요.")
            }
            if (!audioBoundary.acceptRead()) continue
            val avgAbs = averageAbsAmplitude(buffer, read)
            playbackSignal?.observe(hasSignal = avgAbs > 0, nowMs = SystemClock.elapsedRealtime())
            if (read == 0) {
                delay(10)
                continue
            }

            if (cloud.offerPcm(buffer, read)) signals.listening()
        }
    }

    private fun discardPendingAudio(
        record: AudioRecord,
        buffer: ByteArray,
        captureContext: CoroutineContext
    ): Boolean {
        repeat(32) {
            captureContext.ensureActive()
            val read = record.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
            captureContext.ensureActive()
            if (read < 0) throw IllegalStateException("일시정지 오디오를 비우지 못했습니다 ($read). 다시 시작해 주세요.")
            if (read == 0) return true
        }
        return false
    }

    private fun buildAudioRecord(): AudioRecord? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            signals.hint("음성 캡처를 위해 마이크(녹음) 권한을 허용해 주세요.")
            return null
        }
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CHUNK_BYTES * 8)

        return when (audioSource) {
            AudioSource.SYSTEM -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    signals.hint("시스템 오디오 캡처는 Android 10 이상에서 사용할 수 있습니다. 마이크 모드로 전환해 주세요.")
                    return null
                }
                val projection = mediaProjection
                    ?: run {
                        signals.hint("화면 캡처 권한이 없습니다. 시스템 오디오를 다시 시작해 주세요.")
                        return null
                    }
                val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(minBuf)
                    .build()
            }
            AudioSource.MIC -> {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(minBuf)
                    .build()
            }
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        /** ~100ms capture reads; cumulative recognition is independently throttled. */
        private const val CHUNK_BYTES = 3200
        private const val NO_CAPTURABLE_AUDIO_MESSAGE =
            "동영상 소리가 들리지 않습니다. 재생 여부와 음량을 확인해 주세요. 일부 앱은 소리 캡처를 제한합니다. (AU-01)"

        private fun averageAbsAmplitude(pcmData: ByteArray, length: Int): Int {
            var sum = 0L
            var samples = 0
            var i = 0
            val end = minOf(length, pcmData.size) - 1
            while (i < end) {
                val low = pcmData[i].toInt() and 0xFF
                val high = pcmData[i + 1].toInt()
                val sample = (high shl 8) or low
                sum += abs(sample)
                samples += 1
                i += 2
            }
            return if (samples == 0) 0 else (sum / samples).toInt()
        }
    }
}

