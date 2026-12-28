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
        // A regular frame stays on the fast path. A manual retry can recover a
        // missing language even when the primary pass only saw Japanese.
        val inconclusive = language == null
        val candidates = buildList {
            if (inconclusive || language == "zh" || (detailed && (fullPage || language == "ja"))) add("zh")
            if (detailed || inconclusive || blocks.any { scriptOf(it.text) == "en" }) add("en")
        }
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            val lines = read(candidate, false)
            val specialist = lines.mapNotNull { it.cleaned(candidate, width, height, false, fullPage) }
                .filter { scriptOf(it.text) == candidate }
            if (specialist.isEmpty()) continue
            // A narrow fragment may be entirely inside a longer line. Overlap
            // identifies the location but does not prove that the line is complete.
            val annotated = blocks.filter { it.hasFurigana }
            val retained = regular.mapNotNull { it.cleaned(source, width, height, false, fullPage) }.filter { old ->
                scriptOf(old.text) != candidate || annotated.any { it.overlapsReading(old) } || specialist.any { newer ->
                    newer.overlapsReading(old) && !newer.keepsDialogue(old, candidate)
                }
            }
            val preferred = mergeComicReadings(retained, specialist)
            val corrections = preferred + regular.filter { original ->
                preferred.none { it.overlapsReading(original) }
            }
            val result = groupComicText(source, width, height, corrections, stats = stats, fullPage = fullPage)
            if (result.isEmpty()) continue
            regular = corrections
            blocks = result
            language = detectComicLanguage(blocks)
            if (!detailed && inconclusive && blocks.none { scriptOf(it.text) == "en" }) break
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
