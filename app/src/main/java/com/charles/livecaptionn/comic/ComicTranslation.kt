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

private fun comicBatches(pieces: List<Piece>, online: Boolean): List<List<Piece>> {
    if (!online) return pieces.chunked(1)
    val batches = mutableListOf<List<Piece>>()
    var start = 0
    var chars = 0
    for ((i, piece) in pieces.withIndex()) {
        val text = piece.text
        if (i - start == COMIC_REQUEST_ITEMS || chars + text.length > COMIC_REQUEST_CHARS) {
            batches += pieces.subList(start, i)
            start = i
            chars = 0
        }
        chars += text.length
    }
    if (start < pieces.size) batches += pieces.subList(start, pieces.size)
    // Keep an answer with its cue when both are already due. Never repeat a cached
    // line, add a request or exceed either of the relay limits to provide context.
    for (i in 1 until batches.size) {
        val previous = batches[i - 1]
        val next = batches[i]
        if (previous.size > 1 && next.size < COMIC_REQUEST_ITEMS &&
            next.first().cue == previous.last().text &&
            next.sumOf { it.text.length } + previous.last().text.length <= COMIC_REQUEST_CHARS) {
            batches[i - 1] = previous.dropLast(1)
            batches[i] = listOf(previous.last()) + next
        }
    }
    return batches
}

internal data class ComicResult(
    val requested: Int, val displayed: Int, val untranslated: Int,
    val retained: Int = 0, // intentional original, excluded from untranslated
    val nonKorean: Int = 0, // suspicious non-Korean replacements, included in untranslated
)

private data class Piece(val language: String, val text: String, val cue: String? = null) {
    // NUL is never a valid OCR request character. Only text is sent to the provider.
    val key get() = if (cue == null) "$language:$text" else "$language:$text\u0000$cue"
}

private fun dialogueCue(language: String, reply: String, previous: String): String? {
    // A short "Right!" can mean a direction or agreement. Ignore a bare
    // interjection, numbered labels and long paragraphs as context.
    if (reply.length > 16 || reply.any(Char::isDigit) || previous.length > COMIC_LINE_CHARS) return null
    val latin = language == "en"
    if (reply.count(Char::isLetter) > (if (latin) 8 else 4)) return null
    val hasQuestion = previous.any { it == '?' || it == '？' }
    return previous.takeIf { hasQuestion || previous.count(Char::isLetter) >= (if (latin) 8 else 5) }
}

// Only unambiguous signs count as intentionally retained. Capitals alone
// would incorrectly suppress dialogue such as GO, WAIT, HELP or NO.
private val acronyms = setOf("AI", "DNA", "FBI", "CIA", "GPS", "NASA", "TV", "UFO", "USA", "USB", "VIP")
private val namedLabel = Regex("""(?:[A-Z]\.){2,6}|(?:Mr|Mrs|Ms|Dr|Prof)\.? [A-Z][a-z]+(?: [A-Z][a-z]+)?""")
private fun String.hasHangul() = any { it in '가'..'힣' || it in '\u1100'..'\u11ff' || it in '\u3130'..'\u318f' }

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
    private var pageKeys = emptyMap<ComicBlock, List<Piece>>()
    private var previousJapanese = false
    private var pageHint = false

    // A region retry may exclude the original question or Japanese kana hint.
    // Match the original bubble, including the normal OCR shift of a few pixels.
    private fun previousPieces(block: ComicBlock): List<Piece>? = pageKeys[block]
        ?: pageKeys.entries.firstOrNull { (old, _) ->
            old.text == block.text && old.overlapsReading(block)
        }?.value

    suspend fun run(
        blocks: List<ComicBlock>,
        refresh: Boolean = false,
        missingOnly: Boolean = false,
        progressive: Boolean = true,
        display: (List<ComicBlock>) -> Unit,
    ): ComicResult {
        currentCoroutineContext().ensureActive()
        val auto = source == RecognitionLanguages.AUTO
        val hasKana = auto && blocks.any { it.hasFurigana || scriptOf(it.text) == "ja" }
        if (!refresh) pageHint = previousJapanese
        val languages = blocks.map { block ->
            when {
                block.text.none(Char::isLetter) -> null
                auto && block.hasFurigana -> "ja"
                auto -> comicLanguage(block.text, hasKana, pageHint)
                else -> source
            }
        }
        val parts = blocks.mapIndexed { i, block ->
            val language = languages[i] ?: return@mapIndexed emptyList()
            require(language in comicLanguages)
            if (missingOnly) {
                val cached = previousPieces(block)
                // A closer look may reveal ruby that was invisible on the first pass.
                // Reuse missing context, but never pin this kanji to a previous Chinese guess.
                if (cached != null && !(auto && block.hasFurigana && cached.any { it.language != "ja" })) {
                    return@mapIndexed cached
                }
            }
            val cue = if (online && languages.getOrNull(i - 1) == language)
                dialogueCue(language, block.text, blocks[i - 1].text) else null
            comicParts(block.text).map { Piece(language, it, cue) }
        }
        if (!refresh) pageKeys = blocks.zip(parts).toMap()
        else if (auto && blocks.any { it.hasFurigana }) {
            val annotated = blocks.zip(parts).filter { it.first.hasFurigana }
            pageKeys = pageKeys.filterKeys { old ->
                annotated.none { (new, _) -> new.text == old.text && new.overlapsReading(old) }
            } + annotated
            previousJapanese = true
        }
        val pieces = parts.flatten().distinct()
        val numeric = blocks.count { it.text.any(Char::isDigit) && it.text.none(Char::isLetter) }
        if (pieces.isEmpty()) return ComicResult(0, 0, 0, retained = numeric)
        if (auto && !refresh) previousJapanese = hasKana
        val page = mutableMapOf<Piece, String>()
        val rejected = mutableSetOf<Piece>()
        for (piece in pieces) memory[piece.key]?.let { page[piece] = it }
        // A requested reread of a complete page still forces a fresh translation.
        // When new lines appear, or a previous batch failed, reuse the good pieces.
        val fullRefresh = refresh && !missingOnly && page.size == pieces.size
        if (fullRefresh) page.clear()
        // A trailing number split from a long paragraph belongs in the translation.
        for (piece in pieces) if (piece.text.none(Char::isLetter)) page[piece] = piece.text
        var published = 0
        fun original(sequence: List<Piece>) = sequence.all { page[it] == it.text }
        fun publish() {
            val visible = blocks.mapIndexedNotNull { index, block ->
                val sequence = parts[index]
                if (original(sequence) || sequence.any { it !in page }) return@mapIndexedNotNull null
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
            for (batch in comicBatches(items, online)) {
                currentCoroutineContext().ensureActive()
                val chunk = batch.map { it.text }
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
                batch.forEachIndexed { i, piece ->
                    val text = piece.text
                    val value = results[i].trim()
                    val verified = when {
                        value.hasHangul() -> value
                        !unchanged(text, value) -> {
                            rejected += piece
                            return@forEachIndexed
                        }
                        text in acronyms || namedLabel.matches(text) -> text
                        else -> return@forEachIndexed
                    }
                    page[piece] = verified
                    if (!fullRefresh) memory.put(piece.key, verified)
                }
                if (!refresh && progressive) publish()
            }
        }
        if (fullRefresh && page.size == pieces.size) {
            // A failed/cancelled refresh must not poison the previous good translation.
            page.forEach { (piece, translated) -> memory.put(piece.key, translated) }
        }
        // A file only needs the final layout, even when local translation returns one line at a time.
        if (refresh || !progressive) publish()
        val retained = numeric + parts.count { it.isNotEmpty() && original(it) }
        return ComicResult(requested, published, blocks.size - published - retained, retained,
            nonKorean = parts.count { sequence -> sequence.any { it in rejected } })
    }

    fun clear() {
        memory.clear()
        pageKeys = emptyMap()
        previousJapanese = false
        pageHint = false
    }
}
