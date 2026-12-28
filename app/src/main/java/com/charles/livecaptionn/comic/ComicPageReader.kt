package com.charles.livecaptionn.comic

import com.charles.livecaptionn.settings.RecognitionLanguages
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** All candidates belong to one frame. Never persist an early preview's language. */
internal suspend fun readComicPage(
    source: String,
    width: Int,
    height: Int,
    detailed: Boolean,
    stats: ComicReadStats = ComicReadStats(),
    recoverSmall: (suspend (String, List<ComicBlock>, List<ComicBlock>) -> List<ComicBlock>)? = null,
    read: suspend (language: String, enlarged: Boolean) -> List<ComicBlock>,
): List<ComicBlock> {
    val automatic = source == RecognitionLanguages.AUTO
    val primary = if (automatic) "ja" else source
    var regular = read(primary, false)
    var blocks = groupComicText(source, width, height, regular, stats = stats)
    var language = if (automatic) detectComicLanguage(blocks) else source
    if (automatic && language != primary) {
        val candidates = language?.let { listOf(it) } ?: listOf("zh", "en")
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            val lines = read(candidate, false)
            if (groupComicText(candidate, width, height, lines).isEmpty()) continue
            // A specialist may mistake a different script for its own. Preserve other
            // languages at their original coordinates before merging its corrections.
            val other = regular.filter { scriptOf(it.text)?.let { script -> script != candidate } == true }
            val specialist = lines.filter { scriptOf(it.text) == candidate }
            regular = mergeComicReadings(other, specialist) + regular.filter { original ->
                original !in other && specialist.none { it.overlapsReading(original) }
            }
            blocks = groupComicText(source, width, height, regular, stats = stats)
            language = detectComicLanguage(blocks)
            if (blocks.isNotEmpty()) break
        }
    }
    currentCoroutineContext().ensureActive()
    val model = language ?: primary
    val extra = when {
        detailed || blocks.isEmpty() -> read(model, true)
        recoverSmall != null -> recoverSmall(model, regular, blocks)
        regular.any { it.smallCandidate(width, height) } -> read(model, true)
        else -> return blocks
    }
    if (extra.isEmpty()) return blocks
    stats.enlarged = true
    return groupComicText(source, width, height, regular, extra, stats, enlarged = true)
}
