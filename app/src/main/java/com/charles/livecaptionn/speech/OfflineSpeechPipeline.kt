package com.charles.livecaptionn.speech

import com.charles.livecaptionn.service.CaptionTranslationQueue
import com.charles.livecaptionn.service.DEFAULT_PARTIAL_INTERVAL_MILLIS
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

internal class OfflineSpeechPipeline(
    private val session: OfflineSttSession,
    private val onResult: (SpeechResult) -> Unit,
    private val onSkippedAudio: () -> Unit = {},
    private val onFailure: (String) -> Unit = {},
    workerContext: CoroutineContext = Dispatchers.IO,
    private val onProcessing: (Boolean) -> Unit = {},
    private val onRecognitionLimit: () -> Unit = {},
    private val sourceLanguageCode: String = "auto",
    private val detectLanguage: ((ByteArray) -> String?)? = null,
    private val onLanguageIdentified: (Long, String?) -> Unit = { _, _ -> },
    private val onRecognitionLatency: (Long, Long) -> Unit = { _, _ -> },
    private val onRevisionConflict: () -> Unit = {},
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val capture: CaptureSignalState = CaptureSignalState({}, {}),
    private val isCaptureLive: () -> Boolean = { true },
    private val timing: OfflineSpeechTiming = OfflineSpeechTiming.BASELINE,
    private val translateOfflineVideo: Boolean = false
) {
    private val lock = Any()
    private val finishMutex = Mutex()
    private val segmenter = SpeechPcmSegmenter(timing)
    private val sentences = StableSentenceCommitter()
    private val languages = ConcurrentHashMap<Long, String>()
    private val workerScope = CoroutineScope(workerContext + SupervisorJob())
    @Volatile private var finishing = false
    private var finished = false
    @Volatile private var previewIntervalBytes = previewBytes(0L)
    @Volatile private var confirmWindowId: Long? = null

    private fun previewBytes(elapsedMs: Long) = timing.previewMillis(elapsedMs) * 32 // 16 kHz PCM16 mono
    @Volatile var failureMessage: String? = null
        private set
    // The tail belongs to the interval that supplied its PCM, including during stop.
    private var audioGeneration = capture.pauseGeneration
    private data class RecognitionWork(val window: SpeechAudioWindow, val submittedAtMs: Long, val generation: Long)
    private val languageQueue = CaptionTranslationQueue<RecognitionWork>(
        workerScope, nowMs = nowMs
    ) { work ->
        if (!capture.accepts(work.generation)) return@CaptionTranslationQueue
        val window = work.window
        val language = try { detectLanguage?.invoke(window.pcm) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Throwable) { null }
        capture.publishIfCurrent(work.generation) {
            if (language != null) languages[window.id] = language
            languages.keys.removeAll { it < window.id - 4 }
            onLanguageIdentified(window.id, language)
        }
    }
    private val queue = CaptionTranslationQueue<RecognitionWork>(
        scope = workerScope,
        partialIntervalMillis = 0L,
        nowMs = nowMs,
        maxPendingFinals = 2,
        isCaptureLive = { !finishing && isCaptureLive() },
        onFinalDropped = { capture.publishIfCurrent(it.generation, onSkippedAudio) }
    ) { work -> decode(work) }

    fun feed(pcm: ByteArray, length: Int = pcm.size, generation: Long = capture.pauseGeneration): Boolean = synchronized(lock) {
        if (finishing || failureMessage != null || !capture.accepts(generation)) return false
        audioGeneration = generation
        val speech = try {
            session.isSpeech(pcm, length)
        } catch (failure: Throwable) {
            throw IllegalStateException("음성 구간 감지에 실패했습니다. 다시 시작해 주세요.", failure)
        }
        val segments = segmenter.feedSegments(pcm, length, speech)
        segments.forEach { queue.submitFinal(RecognitionWork(it, nowMs(), generation)) }
        // The segmenter already throttles by newly captured audio. Skip previews close
        // to the earliest final boundary instead of delaying each eligible preview.
        val preview = if (queue.pendingFinalCount == 0) {
            segmenter.previewSegment(previewIntervalBytes, DEFAULT_PARTIAL_INTERVAL_MILLIS, confirmWindowId)
        } else null
        if (preview != null) queue.submitPartial(RecognitionWork(preview, nowMs(), generation))
        segments.isNotEmpty()
    }

    private fun submitTail(tail: SpeechAudioWindow?) {
        if (tail != null && capture.accepts(audioGeneration))
            queue.submitFinal(RecognitionWork(tail, nowMs(), audioGeneration))
    }

    fun pauseBoundary() = synchronized(lock) {
        if (finishing || failureMessage != null) return
        submitTail(segmenter.pauseBoundarySegment())
        session.resetSpeechGate()
    }

    suspend fun finish() = withContext(NonCancellable) {
        finishMutex.withLock {
            synchronized(lock) {
                if (finished) {
                    failureMessage?.let { throw IllegalStateException(it) }
                    return@withContext
                }
                finishing = true
                submitTail(segmenter.finishSegment())
            }
            try {
                queue.finish(timeoutMillis = Long.MAX_VALUE)
                languageQueue.finish(timeoutMillis = Long.MAX_VALUE)
            } finally {
                try { session.close() } finally {
                    synchronized(lock) { finished = true }
                    workerScope.cancel()
                }
            }
            failureMessage?.let { throw IllegalStateException(it) }
        }
    }

    private fun decode(work: RecognitionWork) {
        if (!capture.accepts(work.generation)) return
        val window = work.window
        val startedAtMs = nowMs()
        onProcessing(true)
        try {
            val text = session.transcribe(window.pcm, sourceLanguageCode)
            if (text.isNotBlank()) {
                capture.publishIfCurrent(work.generation) {
                    val committed = sentences.accept(window.id, text, window.isFinal)
                    // Reserve half the new 1 s interval for headroom, including any queue wait.
                    if (translateOfflineVideo && timing == OfflineSpeechTiming.BASELINE && committed.pendingSentence &&
                        nowMs() - work.submittedAtMs in 0L..500L) {
                        confirmWindowId = window.id
                    }
                    if (committed.revisionConflict) onRevisionConflict()
                    if (committed.sentences.isNotEmpty()) onResult(SpeechResult(
                        committed.sentences.joinToString("\n"), isFinal = true,
                        detectedLanguageCode = languages[window.id], audioWindowId = window.id))
                }
                if (window.isFinal && sourceLanguageCode == "auto" && detectLanguage != null &&
                    capture.accepts(work.generation)) languageQueue.submitFinal(work)
            }
        } catch (_: RecognitionOutputLimitException) {
            capture.publishIfCurrent(work.generation, onRecognitionLimit)
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Throwable) {
            val message = "음성 인식에 실패했습니다. 인식을 중지하고 다시 시작해 주세요."
            val notify = synchronized(lock) {
                val firstFailure = failureMessage == null
                failureMessage = message
                firstFailure && !finishing
            }
            queue.cancel()
            if (notify) onFailure(message)
        } finally {
            capture.publishIfCurrent(work.generation) {
                previewIntervalBytes = previewBytes(nowMs() - startedAtMs)
                onRecognitionLatency((nowMs() - work.submittedAtMs).coerceAtLeast(0),
                    (startedAtMs - work.submittedAtMs).coerceAtLeast(0))
            }
            onProcessing(false)
        }
    }
}
