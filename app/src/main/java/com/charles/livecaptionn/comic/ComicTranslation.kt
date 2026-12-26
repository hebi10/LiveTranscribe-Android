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
        listOf(repository.translate(texts.single(), language, "ko", false))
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

internal class ComicTranslation(
    private val online: Boolean,
    private val source: String,
    private val translate: suspend (language: String, texts: List<String>) -> List<String>,
) {
    private val memory = ComicMemory()

    suspend fun run(blocks: List<ComicBlock>, refresh: Boolean = false, display: (List<ComicBlock>) -> Unit) {
        currentCoroutineContext().ensureActive()
        // Resolve once on the confirmed page, before splitting or looking up cached
        // text. The same Han characters can mean different things across languages.
        val language = if (source == RecognitionLanguages.AUTO) detectComicLanguage(blocks) ?: return else source
        require(language in comicLanguages)
        fun cacheKey(text: String) = "$language:$text"
        val parts = blocks.map { it.text }.distinct().associateWith(::comicParts)
        val texts = parts.values.flatten().distinct()
        // The bounded session cache can evict early entries while this page is still visible.
        val page = mutableMapOf<String, String>()
        if (!refresh) {
            for (text in texts) memory[cacheKey(text)]?.let { page[text] = it }
        }
        var published = 0
        fun publish() {
            val visible = blocks.mapNotNull { block ->
                val pieces = parts.getValue(block.text)
                // Never obscure the original until we can display the whole bubble.
                if (pieces.any { it !in page }) return@mapNotNull null
                block.copy(text = pieces.joinToString(" ") { page.getValue(it) })
            }
            if (visible.size > published) {
                published = visible.size
                display(visible)
            }
        }
        publish()
        val missing = texts.filterNot { it in page }
        var retried = false
        for (chunk in comicBatches(missing, online)) {
            currentCoroutineContext().ensureActive()
            val results = try {
                translate(language, chunk)
            } catch (busy: ComicRateLimited) {
                // A cancelled HTTP call can still occupy the relay's single slot for this installation.
                // Retry only the current page once, with a fresh proof and nonce.
                if (!online || retried || !busy.retryAllowed || busy.retryAfterMs > 0) throw busy
                retried = true
                delay(1_250L)
                translate(language, chunk)
            }
            currentCoroutineContext().ensureActive()
            check(results.size == chunk.size && results.all { it.isNotBlank() })
            chunk.forEachIndexed { i, text ->
                page[text] = results[i]
                if (!refresh) memory.put(cacheKey(text), results[i])
            }
            if (!refresh) publish()
        }
        if (refresh) {
            // Commit an explicit refresh only after every batch has passed validation.
            // A failure or cancellation must not poison the previous good translation.
            page.forEach { (text, translated) -> memory.put(cacheKey(text), translated) }
            publish()
        }
    }

    fun clear() = memory.clear()
}
