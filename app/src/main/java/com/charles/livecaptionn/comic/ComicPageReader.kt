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
    read: suspend (language: String, enlarged: Boolean) -> List<ComicBlock>,
): List<ComicBlock> {
    val automatic = source == RecognitionLanguages.AUTO
    // Start with the recognizer that can distinguish kana from Han and Latin.
    val primary = if (automatic) "ja" else source
    var regular = read(primary, false)
    var fallback = emptyList<ComicBlock>()
    var blocks = groupComicText(source, width, height, regular)
    var language = if (automatic) detectComicLanguage(blocks) else source
    if (automatic && language != primary) {
        // Re-read with the matching model for simplified characters or English
        // spacing. Only an inconclusive first pass needs both alternatives.
        val candidates = language?.let { listOf(it) } ?: listOf("zh", "en")
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            val lines = read(candidate, false)
            // Prefer the specialist's spelling, keeping lines it missed at other
            // positions. Both passes go through the same menu and privacy filters.
            val result = groupComicText(candidate, width, height, lines, regular)
            if (result.isEmpty()) continue
            language = candidate
            fallback = regular
            regular = lines
            blocks = result
            break
        }
    }
    if (blocks.isNotEmpty() && !detailed) return blocks
    // Enlarge a single set of strips, including when the page appears blank.
    currentCoroutineContext().ensureActive()
    val lines = read(language ?: primary, true)
    return if (blocks.isEmpty()) groupComicText(source, width, height, lines)
    else groupComicText(language ?: source, width, height, regular, fallback + lines)
}
