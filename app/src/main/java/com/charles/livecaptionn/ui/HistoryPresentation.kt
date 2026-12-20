package com.charles.livecaptionn.ui

import com.charles.livecaptionn.data.TranscriptEntry

/** Search never mutates stored transcripts or the original ordering. */
internal fun filterHistoryEntries(entries: List<TranscriptEntry>, query: String): List<TranscriptEntry> {
    val term = query.trim()
    if (term.isEmpty()) return entries
    return entries.filter { entry ->
        entry.originalText.contains(term, ignoreCase = true) ||
            entry.translatedText.contains(term, ignoreCase = true)
    }
}

internal fun historyResultLabel(total: Int, matching: Int, query: String): String = when {
    total == 0 -> "저장된 기록이 없습니다"
    query.isBlank() -> "저장된 기록 ${total}개"
    else -> "검색 결과 ${matching}개 / 전체 ${total}개"
}

/** Preserve the full text and line breaks even if the history card is collapsed. */
internal enum class HistoryCopy(val label: String) {
    TRANSLATION("번역문 복사"),
    ORIGINAL("원문 복사"),
    BOTH("둘 다 복사");

    fun textOf(entry: TranscriptEntry): String? {
        val translation = entry.translatedText.takeIf { it.isNotBlank() }
        val original = entry.originalText.takeIf { it.isNotBlank() }
        return when (this) {
            TRANSLATION -> translation
            ORIGINAL -> original
            BOTH -> if (translation != null && original != null) "$translation\n$original" else null
        }
    }
}
