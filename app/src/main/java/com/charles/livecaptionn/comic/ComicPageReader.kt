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
    fullPage: Boolean = false,
    read: suspend (language: String, enlarged: Boolean) -> List<ComicBlock>,
): List<ComicBlock> {
    val automatic = source == RecognitionLanguages.AUTO
    val primary = if (automatic) "ja" else source
    var regular = read(primary, false)
    var blocks = groupComicText(source, width, height, regular, stats = stats, fullPage = fullPage)
    var language = if (automatic) detectComicLanguage(blocks) else source
    if (automatic) {
        // Only request a specialist when the first pass is inconclusive or provides
        // evidence for that script. A mixed page can need English word spacing too.
        val inconclusive = language == null
        val candidates = buildList {
            if (inconclusive || language == "zh") add("zh")
            if (inconclusive || blocks.any { scriptOf(it.text) == "en" }) add("en")
        }
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            val lines = read(candidate, false)
            val specialist = lines.mapNotNull { it.cleaned(candidate, width, height, false, fullPage) }
                .filter { scriptOf(it.text) == candidate }
            if (specialist.isEmpty()) continue
            // A specialist may misread the other script. Keep its original coordinates.
            val other = regular.filter { line ->
                line.cleaned(source, width, height, false, fullPage)?.let { scriptOf(it.text) != candidate } == true
            }
            val preferred = mergeComicReadings(other, specialist)
            val corrections = preferred + regular.filter { original ->
                preferred.none { it.overlapsReading(original) }
            }
            val result = groupComicText(source, width, height, corrections, stats = stats, fullPage = fullPage)
            if (result.isEmpty()) continue
            regular = corrections
            blocks = result
            language = detectComicLanguage(blocks)
            if (inconclusive && blocks.none { scriptOf(it.text) == "en" }) break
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
    return groupComicText(source, width, height, regular, extra, stats, enlarged = true, fullPage = fullPage)
}
