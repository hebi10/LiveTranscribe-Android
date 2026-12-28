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
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.io.ByteArrayOutputStream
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

/** Captures PCM continuously; local recognition runs in a separate bounded worker. */
internal class StreamingSttEngine(
    private val context: Context,
    private val audioSource: AudioSource,
    private val mediaProjection: MediaProjection?,
    private val languageCode: String,
    private val localSttClient: LocalQwenSttClient,
    private val scope: CoroutineScope,
    private val onResult: (SpeechResult) -> Unit,
    private val onError: (String?) -> Unit = {},
    private val onUtteranceAudio: ((ByteArray) -> Unit)? = null,
    private val onSkippedAudio: () -> Unit = {},
    private val onHint: (String?) -> Unit = {},
    private val onRecognitionProcessing: (Boolean) -> Unit = {},
    private val onRecognitionLimit: () -> Unit = {},
    private val detectLanguage: ((ByteArray) -> String?)? = null,
    private val onLanguageIdentified: (Long, String?) -> Unit = { _, _ -> },
    private val onRecognitionLatency: (Long, Long) -> Unit = { _, _ -> },
    private val onRevisionConflict: () -> Unit = {},
    private val cloud: CloudSpeechPipeline? = null,
    private val isCaptureLive: () -> Boolean = { true },
    private val offlineTiming: OfflineSpeechTiming = OfflineSpeechTiming.BASELINE,
    private val translateOfflineVideo: Boolean = false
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
        val drained = cloud?.finish() ?: true
        signals.stopped()?.let { throw IllegalStateException(it) }
        check(drained) { "마지막 음성 구간의 처리를 완료하지 못했습니다." }
    }

    fun preventCloudInput() {
        cloud?.endInput()
    }

    fun abortCloud() {
        cloud?.abort()
    }

    fun retryIfDelayed() {
        if (lifecycle.isRunning && !signals.paused) cloud?.retryIfDelayed()
    }

    override fun pause() {
        if (!lifecycle.isRunning) return
        cloud?.pause()
        signals.pause()
    }

    override fun resume() {
        if (!lifecycle.isRunning) return
        cloud?.resume()
        signals.resume(listening = cloud == null)
    }

    private fun stopMediaProjection() {
        val projection = mediaProjection ?: return
        if (projectionStopped.compareAndSet(false, true)) {
            try { projection.stop() } catch (_: RuntimeException) { }
        }
    }

    private suspend fun runCapture(owner: CaptureLifecycle.Owner) {
        var localSession: OfflineSttSession? = null
        var pipeline: OfflineSpeechPipeline? = null
        val ownerContext = currentCoroutineContext()
        var record: AudioRecord? = null
        try {
            val sourceMode = languageCode.lowercase(java.util.Locale.ROOT).substringBefore('-')
            check(sourceMode in setOf("auto", "en", "ja")) {
                "지원하지 않는 음성 인식 모드입니다. 자동 감지·영어·일본어 중에서 선택해 주세요."
            }
            if (cloud == null) {
                val openedSession = localSttClient.openSession()
                localSession = openedSession
                pipeline = OfflineSpeechPipeline(
                    session = openedSession,
                    capture = signals,
                    isCaptureLive = { ownerContext.isActive && isCaptureLive() },
                    timing = offlineTiming,
                    translateOfflineVideo = translateOfflineVideo,
                    onResult = onResult,
                    onSkippedAudio = onSkippedAudio,
                    onProcessing = onRecognitionProcessing,
                    onRecognitionLimit = onRecognitionLimit,
                    sourceLanguageCode = sourceMode,
                    detectLanguage = if (sourceMode == "auto") detectLanguage else null,
                    onLanguageIdentified = onLanguageIdentified,
                    onRecognitionLatency = onRecognitionLatency,
                    onRevisionConflict = onRevisionConflict,
                    onFailure = { message ->
                        if (ownerContext.isActive) signals.fail(message)
                    }
                )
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
            if (cloud == null) signals.ready()
            val stopWatching = cloud?.let(::watchDefaultNetwork)
            try {
                captureLoop(localRecord, pipeline, resumeGenerationAtStart)
            } finally {
                stopWatching?.invoke()
            }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            // AudioRecord.stop can make an in-flight blocking read fail during shutdown.
            currentCoroutineContext().ensureActive()
            abortCloud()
            val defaultMessage = "오디오 캡처에 실패했습니다. 다시 시작해 주세요."
            if (cloud == null) {
                Log.e(TAG, "Audio capture failed", t)
                signals.fail(t.message ?: defaultMessage)
            } else {
                signals.fail(defaultMessage)
            }
        } finally {
            // Capture resources are independent of the copied audio in the native queue.
            owner.clearInterrupt()
            try { record?.stop() } catch (_: Throwable) {}
            try { record?.release() } catch (_: Throwable) {}
            try {
                try {
                    pipeline?.finish()
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Throwable) {
                    // join() does not propagate an owning launch job's failure to stop().
                    signals.fail(failure.message ?: "마지막 음성 구간을 처리하지 못했습니다.")
                }
            } finally {
                try {
                    if (pipeline == null) localSession?.close()
                } finally {
                    stopMediaProjection()
                }
            }
        }
    }

    private suspend fun captureLoop(
        record: AudioRecord,
        pipeline: OfflineSpeechPipeline?,
        resumeGenerationAtStart: Long
    ) {
        val buffer = ByteArray(CHUNK_BYTES) // Maximum read, including online transcription.
        var silentChunkStreak = 0
        val playbackSignal = if (audioSource == AudioSource.SYSTEM) PlaybackSignalWatchdog(signals::hint) else null
        val intervalPcm = ByteArrayOutputStream()
        var voicedChunks = 0
        val audioBoundary = CaptureAudioBoundary(signals, resumeGenerationAtStart) {
            playbackSignal?.reset()
            pipeline?.pauseBoundary()
            intervalPcm.reset()
            voicedChunks = 0
            silentChunkStreak = 0
        }
        val captureContext = currentCoroutineContext()

        while (currentCoroutineContext().isActive) {
            signals.fatalError?.let { throw IllegalStateException(it) }
            if (!audioBoundary.prepareRead {
                    discardPendingAudio(record, buffer, captureContext)
                }) {
                if (signals.paused) signals.awaitResumeOrDrain() else delay(10)
                continue
            }

            if (cloud != null && !cloud.isReady) {
                playbackSignal?.reset()
                signals.connecting()
                val ready = cloud.awaitReady(
                    networkAvailable = ::hasInternetConnection,
                    captureAllowed = ::hasCapturePermission,
                    onRecovering = signals::hint
                )
                if (!ready) {
                    delay(20)
                    continue
                }
                // The recorder may have buffered sound while the remote session was opening.
                while (!discardPendingAudio(record, buffer, captureContext)) {
                    if (signals.paused || !cloud.isReady) break
                }
                if (!audioBoundary.acceptRead() || !cloud.isReady) continue
                signals.ready(listening = false)
            }

            val read = record.read(buffer, 0, cloud?.captureBytes(audioSource) ?: buffer.size)
            currentCoroutineContext().ensureActive()
            signals.fatalError?.let { throw IllegalStateException(it) }
            cloud?.diagnostics?.captureRead(read)
            if (read < 0) {
                cloud?.diagnostics?.fail("capture")
                throw IllegalStateException("오디오 읽기에 실패했습니다 ($read). 오디오 소스를 확인하고 다시 시작해 주세요.")
            }
            if (!audioBoundary.acceptRead() || cloud?.isReady == false) continue
            val avgAbs = averageAbsAmplitude(buffer, read)
            playbackSignal?.observe(hasSignal = avgAbs > 0, nowMs = SystemClock.elapsedRealtime())
            if (read == 0) {
                delay(10)
                continue
            }

            val isSilent = avgAbs < SILENCE_AVERAGE_ABS_THRESHOLD
            silentChunkStreak = if (isSilent) silentChunkStreak + 1 else 0

            if (cloud != null) {
                if (cloud.offerPcm(buffer, read)) {
                    if (!isSilent) cloud.diagnostics?.signalSent()
                    signals.listening()
                }
                continue
            }

            if (onUtteranceAudio != null) {
                if (intervalPcm.size() + read > MAX_LANGUAGE_AUDIO_BYTES) {
                    intervalPcm.reset()
                    voicedChunks = 0
                }
                intervalPcm.write(buffer, 0, read)
                if (!isSilent) voicedChunks++
            }

            val boundary = checkNotNull(pipeline).feed(buffer, read, audioBoundary.generation)

            // Acoustic intervals remain independent of recognized text so language
            // recommendations still work when the selected source is incorrect.
            if (boundary || (isSilent && silentChunkStreak == LANGUAGE_SILENCE_CHUNKS)) {
                if (onUtteranceAudio != null &&
                    intervalPcm.size() >= MIN_LANGUAGE_AUDIO_BYTES && voicedChunks >= 8
                ) {
                    val sample = intervalPcm.toByteArray()
                    signals.publishIfCurrent(audioBoundary.generation) { onUtteranceAudio.invoke(sample) }
                }
                intervalPcm.reset()
                voicedChunks = 0
            }

            if (currentCoroutineContext().isActive) signals.listening()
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

    private fun watchDefaultNetwork(pipeline: CloudSpeechPipeline): (() -> Unit)? {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var previous: Network? = null

            override fun onAvailable(network: Network) {
                val old = previous
                previous = network
                if (old != null && old != network) pipeline.networkChanged()
            }

            override fun onLost(network: Network) {
                if (previous != network) return
                previous = null
                pipeline.networkChanged()
            }
        }
        try {
            manager.registerDefaultNetworkCallback(callback)
        } catch (_: RuntimeException) {
            // Callback slots can be exhausted. Socket errors still drive normal recovery.
            return null
        }
        return { manager.unregisterNetworkCallback(callback) }
    }

    private fun hasInternetConnection(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun hasCapturePermission(): Boolean =
        !projectionStopped.get() && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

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
        private const val TAG = "StreamingSttEngine"
        private const val SAMPLE_RATE = 16_000
        /** Local recognition uses 100 ms. Keep the recorder's capacity independent of online read size. */
        private const val CHUNK_BYTES = 3200
        private const val LANGUAGE_SILENCE_CHUNKS = 7
        private const val MIN_LANGUAGE_AUDIO_BYTES = SAMPLE_RATE * 2
        private const val MAX_LANGUAGE_AUDIO_BYTES = SAMPLE_RATE * 2 * 15
        private const val SILENCE_AVERAGE_ABS_THRESHOLD = 120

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

