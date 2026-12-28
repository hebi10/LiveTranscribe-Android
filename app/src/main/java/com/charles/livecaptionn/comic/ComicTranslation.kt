package com.charles.livecaptionn.comic

import com.charles.livecaptionn.settings.RecognitionLanguages
import com.charles.livecaptionn.translation.TranslationRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class ComicRateLimited(
    val retryAllowed: Boolean = true,
    val retryAfterMs: Long = 0L,
) : java.io.IOException()

internal fun offlineComicTranslation(
    scope: CoroutineScope, repository: TranslationRepository, source: String
): ComicTranslation {
    // The same serial native worker will reuse the model for the first confirmed page.
    scope.launch {
        try {
            repository.prewarm(source, "ko")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The first real request retries loading and reports any persistent error.
        }
    }
    return ComicTranslation(online = false, source = source) { language, texts ->
        listOf(repository.translateComic(texts.single(), language))
    }
}

// The relay limits each request, not the number of bubbles on a page.
private fun comicParts(text: String): List<String> {
    if (text.length <= COMIC_LINE_CHARS) return listOf(text)
    val parts = mutableListOf<String>()
    var start = 0
    while (text.length - start > COMIC_LINE_CHARS) {
        var end = start + COMIC_LINE_CHARS
        if (text[end].isLowSurrogate()) end--
        val window = text.substring(start, end)
        val sentence = window.indexOfLast { it in "。！？.!?" }
        val boundary = if (sentence >= window.length / 2) sentence else window.lastIndexOf(' ')
        if (boundary >= window.length / 2) end = start + boundary + 1
        parts += text.substring(start, end).trim()
        start = end
        while (start < text.length && text[start].isWhitespace()) start++
    }
    if (start < text.length) parts += text.substring(start)
    return parts
}

private fun comicBatches(texts: List<String>, online: Boolean): List<List<String>> {
    if (!online) return texts.chunked(1)
    val batches = mutableListOf<List<String>>()
    var start = 0
    var chars = 0
    for ((i, text) in texts.withIndex()) {
        if (i - start == COMIC_REQUEST_ITEMS || chars + text.length > COMIC_REQUEST_CHARS) {
            batches += texts.subList(start, i)
            start = i
            chars = 0
        }
        chars += text.length
    }
    if (start < texts.size) batches += texts.subList(start, texts.size)
    return batches
}

internal data class ComicResult(val requested: Int, val displayed: Int, val untranslated: Int)

private data class Piece(val language: String, val text: String) {
    val key get() = "$language:$text"
}

// An unchanged word may be a name. Leave it visible in the artwork without
// putting it in the successful cache or spending another request automatically.
private fun unchanged(original: String, result: String): Boolean {
    val source = original.filter { it.isLetterOrDigit() }
    return source.isNotEmpty() && source.equals(result.filter { it.isLetterOrDigit() }, ignoreCase = true)
}

internal class ComicTranslation(
    private val online: Boolean,
    private val source: String,
    private val translate: suspend (language: String, texts: List<String>) -> List<String>,
) {
    private val memory = ComicMemory()
    private var previousJapanese = false
    private var pageHint = false

    suspend fun run(
        blocks: List<ComicBlock>,
        refresh: Boolean = false,
        missingOnly: Boolean = false,
        progressive: Boolean = true,
        display: (List<ComicBlock>) -> Unit,
    ): ComicResult {
        currentCoroutineContext().ensureActive()
        val auto = source == RecognitionLanguages.AUTO
        val hasKana = auto && blocks.any { scriptOf(it.text) == "ja" }
        if (!refresh) pageHint = previousJapanese
        val parts = blocks.map { block ->
            val language = if (auto) comicLanguage(block.text, hasKana, pageHint) else source
            if (language == null) emptyList() else {
                require(language in comicLanguages)
                comicParts(block.text).map { Piece(language, it) }
            }
        }
        val pieces = parts.flatten().distinct()
        if (pieces.isEmpty()) return ComicResult(0, 0, 0)
        if (auto && !refresh) previousJapanese = hasKana
        val page = mutableMapOf<Piece, String>()
        for (piece in pieces) memory[piece.key]?.let { page[piece] = it }
        // A requested reread of a complete page still forces a fresh translation.
        // When new lines appear, or a previous batch failed, reuse the good pieces.
        if (refresh && !missingOnly && page.size == pieces.size) page.clear()
        var published = 0
        fun publish() {
            val visible = blocks.mapIndexedNotNull { index, block ->
                val sequence = parts[index]
                if (sequence.isEmpty() || sequence.any { it !in page }) return@mapIndexedNotNull null
                block.copy(text = sequence.joinToString(" ") { page.getValue(it) })
            }
            if (visible.size > published) {
                published = visible.size
                display(visible)
            }
        }
        if (!refresh && progressive) publish()
        var retried = false
        var requested = 0
        val missing = pieces.filterNot { it in page }.groupBy { it.language }
        for ((language, items) in missing) {
            for (chunk in comicBatches(items.map { it.text }, online)) {
                currentCoroutineContext().ensureActive()
                val results = try {
                    translate(language, chunk)
                } catch (busy: ComicRateLimited) {
                    if (!online || retried || !busy.retryAllowed || busy.retryAfterMs > 0) throw busy
                    retried = true
                    delay(1_250L)
                    translate(language, chunk)
                }
                currentCoroutineContext().ensureActive()
                check(results.size == chunk.size && results.all { it.isNotBlank() })
                requested += chunk.size
                chunk.forEachIndexed { i, text ->
                    val value = results[i].trim()
                    if (unchanged(text, value)) return@forEachIndexed
                    val piece = Piece(language, text)
                    page[piece] = value
                    if (!refresh) memory.put(piece.key, value)
                }
                if (!refresh && progressive) publish()
            }
        }
        if (refresh) {
            // A failed/cancelled refresh must not poison the previous good translation.
            page.forEach { (piece, translated) -> memory.put(piece.key, translated) }
        }
        // A file only needs the final layout, even when local translation returns one line at a time.
        if (refresh || !progressive) publish()
        return ComicResult(requested, published, blocks.size - published)
    }

    fun clear() {
        memory.clear()
        previousJapanese = false
        pageHint = false
    }
}
