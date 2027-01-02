package com.charles.livecaptionn.comic

import com.charles.livecaptionn.settings.RecognitionLanguages
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// A delayed line has 64 px of context on each side. Restrict the 2× first
// pass to small inputs that fit one strip, including low-resolution images.
internal fun tinyComicCrop(width: Int, height: Int) =
    minOf(width, height) <= 192 && maxOf(width, height) <= 640

/** All candidates belong to one frame. Never persist an early preview's language. */
internal suspend fun readComicPage(
    source: String,
    width: Int,
    height: Int,
    detailed: Boolean,
    stats: ComicReadStats = ComicReadStats(),
    recoverSmall: (suspend (String, List<ComicBlock>, List<ComicBlock>) -> List<ComicBlock>)? = null,
    fullPage: Boolean = false,
    columnDivider: (ComicBlock, ComicBlock) -> Boolean = { _, _ -> false },
    read: suspend (language: String, enlarged: Boolean) -> List<ComicBlock>,
): List<ComicBlock> {
    val automatic = source == RecognitionLanguages.AUTO
    val primary = if (automatic) "ja" else source
    val zoomFirst = !detailed && fullPage && tinyComicCrop(width, height)
    if (zoomFirst) stats.enlarged = true
    fun group(lines: List<ComicBlock>) = groupComicText(source, width, height, lines,
        stats = stats, fullPage = fullPage, primaryEnlarged = zoomFirst, columnDivider = columnDivider)
    var regular = read(primary, zoomFirst)
    var blocks = group(regular)
    var language = if (automatic) detectComicLanguage(blocks) else source
    if (automatic) {
        // A regular frame stays on the fast path. A manual retry can recover a
        // missing language even when the primary pass only saw Japanese.
        val inconclusive = language == null
        // Kana elsewhere on the page is not proof that every Han-only balloon is Japanese.
        val mixedHan = !detailed && language == "ja" &&
            blocks.any { !it.hasFurigana && scriptOf(it.text) == "zh" }
        val candidates = buildList {
            if (mixedHan || inconclusive || language == "zh" || (detailed && (fullPage || language == "ja"))) add("zh")
            if (detailed || inconclusive || blocks.any { scriptOf(it.text) == "en" }) add("en")
        }
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            val lines = read(candidate, zoomFirst)
            // A second model can put a different alphabet over the same kana.
            // Compare line boxes here, before combining neighbouring balloons.
            val originals = regular.mapNotNull { it.cleaned(source, width, height, zoomFirst, fullPage) }
            val specialist = lines.mapNotNull { it.cleaned(candidate, width, height, zoomFirst, fullPage) }
                .filter { scriptOf(it.text) == candidate }
                .filter { line ->
                    // In the additional pass only correct a matching line with clear Chinese cues.
                    // Unknown kanji, neighbouring artwork and Japanese names keep their first reading.
                    !mixedHan || candidate != "zh" ||
                        (comicLanguage(line.text, hasKana = true, previousJapanese = false) == "zh" &&
                            originals.any { scriptOf(it.text) == "zh" && it.overlapsReading(line) })
                }
                .withoutKanaConflicts(originals)
            if (specialist.isEmpty()) continue
            // A narrow fragment may be entirely inside a longer line. Overlap
            // identifies the location but does not prove that the line is complete.
            val annotated = blocks.filter { it.hasFurigana }
            val retained = originals.filter { old ->
                scriptOf(old.text) != candidate || annotated.any { it.overlapsReading(old) } || specialist.any { newer ->
                    newer.overlapsReading(old) && !newer.keepsDialogue(old, candidate)
                }
            }
            val preferred = mergeComicReadings(retained, specialist)
            val corrections = preferred + regular.filter { original ->
                preferred.none { it.overlapsReading(original) }
            }
            val result = group(corrections)
            if (result.isEmpty()) continue
            regular = corrections
            blocks = result
            language = detectComicLanguage(blocks)
            if (!detailed && inconclusive && blocks.none { scriptOf(it.text) == "en" }) break
        }
    }
    currentCoroutineContext().ensureActive()
    if (zoomFirst) {
        // The entire input was enlarged. A local recovery would read it again.
        if (blocks.isNotEmpty()) return blocks
        return groupComicText(source, width, height, read(primary, false), stats = stats, fullPage = true, columnDivider = columnDivider)
    }
    val model = language ?: primary
    val extra = when {
        detailed || blocks.isEmpty() -> read(model, true)
        recoverSmall != null -> recoverSmall(model, regular, blocks)
        regular.any { it.smallCandidate(width, height) } -> read(model, true)
        else -> return blocks
    }
    if (extra.isEmpty()) return blocks
    stats.enlarged = true
    return groupComicText(source, width, height, regular, extra, stats, enlarged = true, fullPage = fullPage, columnDivider = columnDivider)
}
