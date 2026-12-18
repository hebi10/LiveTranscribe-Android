package com.charles.livecaptionn.service

import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.overlay.MAX_OVERLAY_MESSAGES
import com.charles.livecaptionn.settings.RecognitionLanguages
import com.charles.livecaptionn.speech.RecognitionStatus
import com.charles.livecaptionn.speech.normalizeRecognizedTranscript
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class CaptionRuntimeLine(
    val id: Long,
    val originalText: String,
    val translatedText: String = "",
    val isFinal: Boolean = false,
    /** Only the translation requested at the recognizer's final boundary is permanent. */
    val finalTranslationCommitted: Boolean = isFinal && translatedText.isNotBlank(),
    val sourceLanguageCode: String = RecognitionLanguages.UNKNOWN,
    /** Links sentence captions to asynchronous language metadata from the same captured audio. */
    val audioWindowId: Long? = null,
    val correctionRanges: List<CaptionCorrectionRange> = emptyList(),
    val correctionHighlightUntilMs: Long = 0L
)

/** Bounded in-memory timings. Never records speech or transcript content. */
data class CaptionLatencyWindow(val samplesMs: List<Long> = emptyList(), val lastQueueMs: Long? = null) {
    val count: Int get() = samplesMs.size
    val averageMs: Long get() = if (samplesMs.isEmpty()) 0L else
        samplesMs.sumOf { it / samplesMs.size } + samplesMs.sumOf { it % samplesMs.size } / samplesMs.size
    val maximumMs: Long get() = samplesMs.maxOrNull() ?: 0L

    /** Work covers processing after dequeue. It is neither native-only nor audiovisual latency. */
    val lastWorkMs: Long? get() = lastQueueMs?.let { queued -> samplesMs.lastOrNull()?.minus(queued) }

    fun record(elapsedMs: Long, queuedMs: Long? = null): CaptionLatencyWindow {
        val elapsed = elapsedMs.coerceAtLeast(0L)
        return CaptionLatencyWindow((samplesMs + elapsed).takeLast(20), queuedMs?.coerceIn(0L, elapsed))
    }
}

internal fun CaptionRuntimeState.recordRecognitionTiming(elapsedMs: Long, queuedMs: Long? = null): CaptionRuntimeState =
    copy(recognitionElapsedMs = elapsedMs.coerceAtLeast(0L),
        recognitionLatency = recognitionLatency.record(elapsedMs, queuedMs))

internal fun CaptionRuntimeState.recordTranslationTiming(elapsedMs: Long, queuedMs: Long? = null): CaptionRuntimeState =
    copy(translationElapsedMs = elapsedMs.coerceAtLeast(0L),
        translationLatency = translationLatency.record(elapsedMs, queuedMs))

data class CaptionRuntimeState(
    val originalText: String = "",
    val translatedText: String = "",
    val transcriptLines: List<CaptionRuntimeLine> = emptyList(),
    val status: RecognitionStatus = RecognitionStatus.IDLE,
    val running: Boolean = false,
    val remainingSeconds: Long? = null,
    val paused: Boolean = false,
    /** Remains running while the owning native worker and final translations finish. */
    val stopping: Boolean = false,
    val recognizing: Boolean = false,
    val translating: Boolean = false,
    val captureHint: String? = null,
    val infoMessage: String? = null,
    val lastError: String? = null,
    /** Number of pending translations skipped to keep up during this session. */
    val skippedTranslations: Int = 0,
    /** Audio segments skipped before recognition during a slow-device backlog. */
    val skippedSpeechSegments: Int = 0,
    val suggestedLanguageCode: String? = null,
    val changingLanguageCode: String? = null,
    val restartLanguageCode: String? = null,
    /** Fixed by the service at session start; retained with reviewable final captions. */
    val sessionPlacement: CaptionPlacement? = null,
    /** Process-local generation, changed only when the service starts a new capture session. */
    val sessionId: Long = 0L,
    /** Queue wait plus recognition compute time, rather than end-to-end video delay. */
    val recognitionElapsedMs: Long = 0L,
    /** Queue wait plus translation compute time for the most recently completed request. */
    val translationElapsedMs: Long = 0L,
    val recognitionLatency: CaptionLatencyWindow = CaptionLatencyWindow(),
    val translationLatency: CaptionLatencyWindow = CaptionLatencyWindow(),
    val processingEngine: CaptionProcessingEngine = CaptionProcessingEngine.OFFLINE,
    val captionTask: CaptionTask = CaptionTask.TRANSLATE,
    val warnedAtSeconds: Long? = null,
    val showTimeWarning: Boolean = false
) {
    val remainingClock: String? get() = remainingSeconds?.takeIf { running && !stopping && it >= 0 }
        ?.let { String.format(Locale.ROOT, "%d:%02d", it / 60, it % 60) }

    val timeWarning: String? get() {
        val start = warnedAtSeconds ?: return null
        if (!running || paused || stopping || !showTimeWarning) return null
        return if (start <= 60) "이용 시간 1분 이하" else "이용 시간 5분 이하"
    }

    val phase: CaptionPhase get() = when {
        stopping -> CaptionPhase.STOPPING
        status == RecognitionStatus.ERROR || !lastError.isNullOrBlank() -> CaptionPhase.ERROR
        paused || status == RecognitionStatus.PAUSED -> CaptionPhase.PAUSED
        recognizing || translating -> CaptionPhase.PROCESSING
        running && status != RecognitionStatus.LISTENING -> CaptionPhase.PREPARING
        running -> CaptionPhase.WAITING
        else -> CaptionPhase.IDLE
    }

    val phaseLabel: String get() {
        val currentPhase = phase
        if (running && processingEngine == CaptionProcessingEngine.OPENAI) {
            if (currentPhase == CaptionPhase.PREPARING) return "OpenAI 연결 중"
            if (currentPhase == CaptionPhase.WAITING) return if (captureHint.isNullOrBlank())
                "OpenAI 음성 전송 중" else "OpenAI 연결 유지 · 재생 소리 없음"
        }
        return captionPhaseLabel(currentPhase, recognizing, translating)
    }

    /** Only actionable capture hints/errors need space in the collapsed overlay. */
    val actionableNotice: String? get() = lastError?.takeIf { it.isNotBlank() }
        ?: captureHint?.takeIf { !stopping && !paused && it.isNotBlank() }

    val restartNotice: String? get() = restartLanguageCode?.let { code ->
        val label = RecognitionLanguages.koreanLabel(code)
        "$label 음성으로 변경했습니다. " +
            if (stopping) "종료 후 번역 다시 시작을 눌러 주세요." else "번역 다시 시작을 눌러 주세요."
    }

    val information: String? get() = listOfNotNull(infoMessage,
        captionBacklogMessage(skippedTranslations, skippedSpeechSegments),
        captionProcessingTimesMessage(recognitionElapsedMs, translationElapsedMs),
        captionLatencySummary(recognitionLatency, translationLatency),
        if (!running) recognitionLatency.lastWorkMs?.let {
            "인식 대기 ${recognitionLatency.lastQueueMs}ms · 처리 ${it}ms"
        } else null,
        if (!running) translationLatency.lastWorkMs?.let {
            "번역 대기 ${translationLatency.lastQueueMs}ms · 처리 ${it}ms"
        } else null)
        .takeIf { it.isNotEmpty() }?.joinToString("\n")
}

internal enum class CaptionNotificationPauseAction { PAUSE, RESUME }

internal data class CaptionNotificationPresentation(
    val message: String,
    val pauseAction: CaptionNotificationPauseAction?
)

internal fun captionNotificationPresentation(runtime: CaptionRuntimeState): CaptionNotificationPresentation {
    if (runtime.stopping) return CaptionNotificationPresentation("마지막 자막 처리 중", null)
    val online = runtime.processingEngine == CaptionProcessingEngine.OPENAI
    if (runtime.paused || runtime.status == RecognitionStatus.PAUSED) {
        val message = if (online) "일시정지 · OpenAI 음성 전송 중지" else "일시정지"
        return CaptionNotificationPresentation(message, CaptionNotificationPauseAction.RESUME)
    }
    val task = if (runtime.captionTask == CaptionTask.TRANSCRIBE) "음성 인식" else "한국어 번역"
    val message = when {
        online && !runtime.captureHint.isNullOrBlank() -> "OpenAI 연결 유지 · 재생 소리 없음"
        online && runtime.status == RecognitionStatus.LISTENING -> "OpenAI $task · 음성 전송 중"
        online -> "OpenAI 연결 중 · $task"
        !runtime.captureHint.isNullOrBlank() -> "재생 소리 대기 중"
        runtime.status != RecognitionStatus.LISTENING -> "$task 준비 중"
        else -> "$task 중"
    }
    return CaptionNotificationPresentation(
        runtime.timeWarning?.let { "$it · $message" } ?: message,
        CaptionNotificationPauseAction.PAUSE
    )
}

private fun captionProcessingTimesMessage(recognitionMs: Long, translationMs: Long): String? {
    if (recognitionMs <= 0L && translationMs <= 0L) return null
    fun seconds(milliseconds: Long) = String.format(Locale.ROOT, "%.1f", milliseconds.coerceAtLeast(0L) / 1_000.0)
    return "최근 처리 시간: 인식 ${seconds(recognitionMs)}초 · 번역 ${seconds(translationMs)}초"
}

private fun captionLatencySummary(recognition: CaptionLatencyWindow, translation: CaptionLatencyWindow): String? {
    if (recognition.count < 3 && translation.count < 3) return null
    fun seconds(value: Long) = String.format(Locale.ROOT, "%.1f", value / 1_000.0)
    return listOfNotNull(
        recognition.takeIf { it.count >= 3 }?.let {
            "인식 최근 ${it.count}건 평균 ${seconds(it.averageMs)}초 · 최대 ${seconds(it.maximumMs)}초"
        },
        translation.takeIf { it.count >= 3 }?.let {
            "번역 최근 ${it.count}건 평균 ${seconds(it.averageMs)}초 · 최대 ${seconds(it.maximumMs)}초"
        }
    ).joinToString("\n")
}

/** Enrich existing captions only; asynchronous detection never appends a second copy. */
internal fun updateCaptionWindowLanguage(
    runtime: CaptionRuntimeState,
    audioWindowId: Long,
    detectedLanguageCode: String?
): CaptionRuntimeState {
    val source = RecognitionLanguages.normalizeDetected(detectedLanguageCode)
    if (source == RecognitionLanguages.UNKNOWN) return runtime
    val updated = runtime.transcriptLines.map { line ->
        if (line.audioWindowId == audioWindowId && line.sourceLanguageCode != source)
            line.copy(sourceLanguageCode = source,
                originalText = normalizeRecognizedTranscript(line.originalText, source)) else line
    }
    return if (updated == runtime.transcriptLines) runtime else runtime.copy(transcriptLines = updated,
        originalText = updated.lastOrNull()?.originalText ?: runtime.originalText)
}

enum class CaptionPhase(val label: String) {
    IDLE("대기"), PREPARING("음성 인식 준비 중"), WAITING("음성 대기 중"),
    PROCESSING("자막 처리 중"), PAUSED("일시정지"), STOPPING("종료 중 · 남은 자막 처리 중"), ERROR("실행 오류")
}

/** Separate recognition and translation while preserving error, pause and stop precedence. */
internal fun captionPhaseLabel(phase: CaptionPhase, recognizing: Boolean, translating: Boolean): String =
    if (phase != CaptionPhase.PROCESSING) phase.label else when {
        recognizing && translating -> "음성 인식·번역 중"
        translating -> "한국어로 번역 중"
        recognizing -> "음성 인식 중"
        else -> phase.label
    }

internal fun stoppingCaptionSession(runtime: CaptionRuntimeState, error: String? = null): CaptionRuntimeState =
    runtime.copy(running = true, stopping = true, lastError = error ?: runtime.lastError, captureHint = null,
        suggestedLanguageCode = null)

/** Destruction before completion cancels work; joining that cancelled work is not a successful drain. */
internal fun interruptedCaptionSession(runtime: CaptionRuntimeState, ownedSessionId: Long?): CaptionRuntimeState =
    if (ownedSessionId == null || runtime.sessionId != ownedSessionId || !runtime.running) runtime
    else stoppingCaptionSession(runtime, runtime.lastError ?:
        "자막 서비스가 종료되어 남은 문장의 처리·저장을 완료하지 못했습니다.")


// The relay may settle several seconds at once. Never run a second billing clock on-device.
private fun CaptionRuntimeState.withBalanceWarning(): CaptionRuntimeState {
    val seconds = remainingSeconds
    val previous = warnedAtSeconds
    if (!running || stopping || paused || seconds == null || seconds <= 0) {
        return if (showTimeWarning) copy(showTimeWarning = false) else this
    }
    if ((seconds <= 60 && (previous == null || previous > 60)) ||
        (seconds <= 300 && previous == null)) {
        return copy(warnedAtSeconds = seconds, showTimeWarning = true)
    }
    // A short notice for six processed seconds. Keep the threshold across pause/resume.
    if (showTimeWarning && previous != null && previous - seconds !in 0L..5L) {
        return copy(showTimeWarning = false)
    }
    return this
}

class CaptionRuntimeStore {
    private val mutable = MutableStateFlow(CaptionRuntimeState())
    val state: StateFlow<CaptionRuntimeState> = mutable.asStateFlow()

    fun update(transform: (CaptionRuntimeState) -> CaptionRuntimeState) {
        mutable.update { transform(it).withBalanceWarning() }
    }

    /** Claim before launching settings I/O; detection cannot turn a second tap into another write. */
    internal fun claimLanguageSuggestion(code: String): Boolean {
        if (code !in setOf("en", "ja")) return false
        while (true) {
            val current = mutable.value
            if (!current.running || current.stopping || current.changingLanguageCode != null ||
                current.suggestedLanguageCode != code) return false
            if (mutable.compareAndSet(current, current.copy(suggestedLanguageCode = null,
                    changingLanguageCode = code))) return true
        }
    }
}


internal fun completedCaptionSession(
    previousFailure: String?,
    terminalFailure: String?,
    drained: Boolean,
    completionMessage: String? = null,
    skippedTranslations: Int = 0,
    skippedSpeechSegments: Int = 0,
    restartLanguageCode: String? = null,
    sessionPlacement: CaptionPlacement? = null,
    retainedLines: List<CaptionRuntimeLine> = emptyList(),
    sessionId: Long = 0L,
    recognitionElapsedMs: Long = 0L,
    translationElapsedMs: Long = 0L,
    recognitionLatency: CaptionLatencyWindow = CaptionLatencyWindow(),
    translationLatency: CaptionLatencyWindow = CaptionLatencyWindow(),
    processingEngine: CaptionProcessingEngine = CaptionProcessingEngine.OFFLINE,
    captionTask: CaptionTask = CaptionTask.TRANSLATE
): CaptionRuntimeState {
    val error = terminalFailure ?: previousFailure ?: if (!drained)
        "번역 종료 시간이 초과되어 마지막 일부 문장이 저장되지 않았습니다." else null
    val canReview = sessionPlacement == CaptionPlacement.SPLIT_SCREEN ||
        (sessionPlacement != null && terminalFailure == null)
    val completedLines = if (canReview)
        retainedLines.filter { line ->
            line.isFinal && when {
                captionTask == CaptionTask.TRANSCRIBE -> line.originalText.isNotBlank()
                processingEngine == CaptionProcessingEngine.OPENAI ->
                    line.finalTranslationCommitted && line.translatedText.isNotBlank()
                else -> line.finalTranslationCommitted && line.originalText.isNotBlank() && line.translatedText.isNotBlank()
            }
        }.takeLast(MAX_OVERLAY_MESSAGES)
            .map { it.copy(correctionRanges = emptyList(), correctionHighlightUntilMs = 0L) }
        else emptyList()
    return CaptionRuntimeState(
        originalText = completedLines.lastOrNull()?.originalText.orEmpty(),
        translatedText = completedLines.lastOrNull()?.translatedText.orEmpty(),
        transcriptLines = completedLines,
        sessionPlacement = sessionPlacement,
        sessionId = sessionId,
        recognitionElapsedMs = recognitionElapsedMs,
        translationElapsedMs = translationElapsedMs,
        recognitionLatency = recognitionLatency,
        translationLatency = translationLatency,
        processingEngine = processingEngine,
        captionTask = captionTask,
        status = if (error == null) RecognitionStatus.IDLE else RecognitionStatus.ERROR,
        lastError = error,
        restartLanguageCode = restartLanguageCode,
        infoMessage = listOfNotNull(completionMessage,
            captionBacklogMessage(skippedTranslations, skippedSpeechSegments))
            .takeIf { it.isNotEmpty() }?.joinToString("\n")
    )
}

internal fun translationBacklogMessage(skipped: Int): String? = if (skipped > 0)
    "번역이 밀려 대기 중인 자막 ${skipped}개를 생략했습니다. 최신 음성부터 이어갑니다." else null

internal fun recordDroppedTranslation(runtime: CaptionRuntimeState, lineId: Long): CaptionRuntimeState {
    val pending = runtime.transcriptLines.firstOrNull { it.id == lineId }
    if (pending == null || !pending.isFinal || pending.finalTranslationCommitted) return runtime
    val skipped = (runtime.skippedTranslations.toLong() + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    return runtime.copy(
        transcriptLines = runtime.transcriptLines.filterNot { it.id == lineId },
        skippedTranslations = skipped
    )
}

internal const val REJECTED_TRANSLATION_MESSAGE = "번역 작업이 종료되어 마지막 일부 문장을 번역하거나 저장하지 못했습니다."

internal fun recordRejectedTranslation(runtime: CaptionRuntimeState, lineId: Long): CaptionRuntimeState =
    recordDroppedTranslation(runtime, lineId).copy(lastError = runtime.lastError ?: REJECTED_TRANSLATION_MESSAGE)

internal fun withRuntimeError(runtime: CaptionRuntimeState, message: String?): CaptionRuntimeState =
    if (runtime.stopping && message == null) runtime else runtime.copy(lastError = message)

internal fun captionBacklogMessage(translations: Int, speech: Int): String? = listOfNotNull(
    if (speech > 0) "음성 구간 ${speech}개에서 인식 내용 일부를 표시하지 못했습니다." else null,
    translationBacklogMessage(translations)
).takeIf { it.isNotEmpty() }?.joinToString("\n")

internal fun recordSkippedSpeechSegment(runtime: CaptionRuntimeState): CaptionRuntimeState {
    val skipped = (runtime.skippedSpeechSegments.toLong() + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    return runtime.copy(
        skippedSpeechSegments = skipped
    )
}

/** An explicit start owns clearing the one-time restart prompt; permission handling stays in Activity. */
internal fun preparedCaptionStart(runtime: CaptionRuntimeState): CaptionRuntimeState =
    runtime.copy(status = RecognitionStatus.IDLE, lastError = null, restartLanguageCode = null, infoMessage = null)

/** A foreground-start failure owns no capture worker and must never enter a draining state. */
internal fun failedCaptionStartup(
    runtime: CaptionRuntimeState,
    attemptedSessionId: Long?,
    error: String
): CaptionRuntimeState = if (attemptedSessionId == null || runtime.sessionId != attemptedSessionId ||
    runtime.running || runtime.stopping) runtime else runtime.copy(
        running = false, stopping = false, recognizing = false, translating = false,
        status = RecognitionStatus.ERROR, lastError = error, captureHint = null
    )

/** Clear retained content only after a service start, so cancelled permission dialogs keep it readable. */
internal fun startedCaptionSession(previous: CaptionRuntimeState = CaptionRuntimeState()): CaptionRuntimeState =
    CaptionRuntimeState(running = true, status = RecognitionStatus.PROCESSING, sessionId = previous.sessionId + 1L)

internal fun manuallySelectedCaptionLanguage(runtime: CaptionRuntimeState, code: String): CaptionRuntimeState =
    if (!runtime.running && runtime.restartLanguageCode != code) runtime.copy(restartLanguageCode = null) else runtime
