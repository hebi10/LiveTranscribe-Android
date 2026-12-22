package com.charles.livecaptionn.overlay

import com.charles.livecaptionn.service.CaptionRuntimeState
import com.charles.livecaptionn.settings.CaptionDisplayMode
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionTask

/** Transient scroll-back only: independent of the disk history preference. */
const val MAX_OVERLAY_MESSAGES = 40
const val MAX_CAPTION_MESSAGES = 2

/**
 * Only matching transcript lines may become visible captions. Raw runtime text
 * cannot be used as a fallback: it may belong to a different speech snapshot.
 */
fun overlayCaptionMessages(
    runtime: CaptionRuntimeState,
    stableCaptions: Boolean = true
): List<OverlayCaptionMessage> = runtime.transcriptLines.mapNotNull { line ->
    val recognitionOnly = runtime.captionTask == CaptionTask.TRANSCRIBE
    val displayText = (if (recognitionOnly) line.originalText else line.translatedText).trim()
    val committed = line.isFinal && (recognitionOnly || line.finalTranslationCommitted)
    val waitForFinal = stableCaptions && runtime.processingEngine != CaptionProcessingEngine.OPENAI
    if (displayText.isBlank() || (waitForFinal && !committed)) null
    else OverlayCaptionMessage(
        id = line.id,
        originalText = if (recognitionOnly) "" else line.originalText.trim(),
        translatedText = displayText,
        isFinal = committed,
        correctionRanges = line.correctionRanges,
        correctionHighlightUntilMs = line.correctionHighlightUntilMs,
        // Pausing freezes the same session. Changing this flag would look like a new row
        // and would scroll a tall final caption back to its first line.
        liveTranslation = runtime.running && !runtime.stopping &&
            runtime.processingEngine == CaptionProcessingEngine.OPENAI && !recognitionOnly,
        onTranslationDrawn = line.onTranslationDrawn
    )
}.takeLast(MAX_OVERLAY_MESSAGES)

/** Streaming translation only changes the unfinished final row. Rebind everything on
 * a new sentence, different history, changed controls, style change or recovery. */
internal fun List<OverlayCaptionMessage>.revisesLiveTail(previous: List<OverlayCaptionMessage>): Boolean {
    if (isEmpty() || size != previous.size) return false
    val old = previous.last()
    val next = last()
    if (!old.liveTranslation || old.isFinal || next.translatedText.isBlank() ||
        old.originalText.isNotEmpty() || old.correctionRanges.isNotEmpty() || next == old) return false
    if (old.copy(translatedText = next.translatedText, isFinal = next.isFinal,
            onTranslationDrawn = next.onTranslationDrawn) != next) return false
    return (0 until lastIndex).all { previous[it] == this[it] }
}

internal fun OverlayUiState.onlyLiveTranslationChanged(previous: OverlayUiState?): Boolean =
    previous != null && !stableCaptions && !minimized && !isPaused && !stopping &&
        overlayStatusLabel(this) != RECOVERING_STATUS && messages.revisesLiveTail(previous.messages) &&
        previous.copy(messages = messages, translatedText = translatedText, transcriptText = transcriptText) == this

/** Apply the same bounds and stability rule at the UI boundary as well. */
fun visibleOverlayMessages(ui: OverlayUiState): List<OverlayCaptionMessage> {
    val committedOnly = ui.stableCaptions || overlayStatusLabel(ui) == RECOVERING_STATUS
    val messages = ui.messages.filter {
        it.translatedText.isNotBlank() && (!committedOnly || it.isFinal)
    }
    val visible = messages.takeLast(when {
        ui.displayMode == CaptionDisplayMode.CHAT -> MAX_OVERLAY_MESSAGES
        ui.readingFocusMode -> 1
        else -> MAX_CAPTION_MESSAGES
    })
    return if (ui.correctionHighlightEnabled) visible else visible.map {
        it.copy(correctionRanges = emptyList(), correctionHighlightUntilMs = 0L)
    }
}
