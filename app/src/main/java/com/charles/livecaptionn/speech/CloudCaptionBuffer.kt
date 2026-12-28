package com.charles.livecaptionn.speech

import com.charles.livecaptionn.cloud.CloudCaptionEvent
import com.charles.livecaptionn.cloud.CloudCaptionTask

internal class CloudCaptionBuffer(
    private val task: CloudCaptionTask,
    private val nextId: () -> Long,
    private val publish: (Long, String, Boolean) -> Unit
) {
    private data class Line(val id: Long, val text: String = "", val finalized: Boolean = false)

    private var translation: Line? = null
    private val speech = linkedMapOf<String, Line>()

    // A Korean sentence often ends with a period before the next space arrives.
    // Do not turn a number split across two deltas (e.g. "3." + "14") into a final.
    val atSentenceEnd: Boolean get() {
        val text = translation?.text?.trimEnd() ?: return true
        return text.endsWith('.') && text.getOrNull(text.lastIndex - 1)?.isLetter() == true
    }

    // Commit acknowledgements precede transcription results. Reserve the same
    // monotonically increasing ID used by the UI without publishing an empty row.
    fun committed(key: String) {
        if (task == CloudCaptionTask.TRANSCRIBE && key !in speech) {
            speech[key] = Line(nextId())
            trimSpeech()
        }
    }

    private fun trimSpeech() {
        if (speech.size <= MAX_SPEECH_ITEMS) return
        val completed = speech.entries.firstOrNull { it.value.finalized }
        speech.remove(completed?.key ?: speech.keys.first())
    }

    fun delta(event: CloudCaptionEvent.Delta) {
        if (task == CloudCaptionTask.TRANSLATE) appendTranslation(event.text)
        else event.id?.let { updateSpeech(it, event.text, isFinal = false) }
    }

    fun final(event: CloudCaptionEvent.Final) {
        if (task == CloudCaptionTask.TRANSCRIBE) updateSpeech(event.id, event.text, isFinal = true)
    }

    fun finish() {
        translation?.let { publish(it.id, it.text, true) }
        translation = null
    }

    private fun appendTranslation(delta: String) {
        var pending = (translation?.text.orEmpty() + delta).trimStart()
        var current = translation
        while (pending.isNotEmpty()) {
            val line = current ?: Line(nextId())
            val boundary = (0 until minOf(pending.length, MAX_TRANSLATION_LINE_LENGTH)).firstOrNull { index ->
                pending[index] in SENTENCE_ENDS ||
                    (pending[index] == '.' && pending.getOrNull(index + 1)?.isWhitespace() == true)
            } ?: -1
            if (boundary < 0 && pending.length < MAX_TRANSLATION_LINE_LENGTH) {
                translation = line.copy(text = pending)
                publish(line.id, pending, false)
                return
            }
            val length = if (boundary >= 0) boundary + 1
                else if (pending[MAX_TRANSLATION_LINE_LENGTH - 1].isHighSurrogate()) MAX_TRANSLATION_LINE_LENGTH - 1
                else MAX_TRANSLATION_LINE_LENGTH
            publish(line.id, pending.take(length), true)
            pending = pending.drop(length).trimStart()
            current = null
        }
        translation = null
    }

    private fun updateSpeech(key: String, text: String, isFinal: Boolean) {
        val line = speech[key] ?: Line(nextId())
        if (line.finalized) return
        val caption = (if (isFinal) text else line.text + text).take(MAX_RECOGNITION_LINE_LENGTH)
        speech[key] = line.copy(text = if (isFinal) "" else caption, finalized = isFinal)
        trimSpeech()
        publish(line.id, caption, isFinal)
    }

    private companion object {
        const val MAX_TRANSLATION_LINE_LENGTH = 160
        const val MAX_RECOGNITION_LINE_LENGTH = 1_600
        const val MAX_SPEECH_ITEMS = 128
        const val SENTENCE_ENDS = "?!。？！\n"
    }
}
