package com.charles.livecaptionn.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.Closeable
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val direct = Executor { it.run() }

/** Create only the bundled recognizers needed during this screen-sharing session. */
internal class ComicOcr(private val source: String, private val fullPage: Boolean = false) : Closeable {
    private val recognizers = mutableMapOf<String, TextRecognizer>()
    private var closed = false
    var lastRead = ComicReadStats()
        private set

    @Synchronized
    private fun recognizer(language: String): TextRecognizer {
        check(!closed)
        return recognizers.getOrPut(language) {
            TextRecognition.getClient(when (language) {
                "ja" -> JapaneseTextRecognizerOptions.Builder().build()
                "zh" -> ChineseTextRecognizerOptions.Builder().build()
                "en" -> TextRecognizerOptions.DEFAULT_OPTIONS
                else -> throw IllegalArgumentException("지원하지 않는 만화 언어입니다.")
            })
        }
    }

    suspend fun read(bitmap: Bitmap) = readPage(bitmap, detailed = false)
    suspend fun readDetailed(bitmap: Bitmap) = readPage(bitmap, detailed = true)

    // One small change usually contains just one line. Keep the manual,
    // multi-model pass for larger changes and explicit region retries.
    suspend fun readSupplement(bitmap: Bitmap): List<ComicBlock> =
        readPage(bitmap, detailed = !tinyComicCrop(bitmap.width, bitmap.height), includeEdges = true)

    /** The caller owns the selected image. Results are relative to its top-left corner. */
    suspend fun readRegion(bitmap: Bitmap): List<ComicBlock> =
        readPage(bitmap, detailed = true, includeEdges = true)

    private suspend fun readPage(
        bitmap: Bitmap, detailed: Boolean, includeEdges: Boolean = fullPage,
    ): List<ComicBlock> = withContext(Dispatchers.Default) {
        val stats = ComicReadStats()
        val checkRuby = detailed && includeEdges && tinyComicCrop(bitmap.width, bitmap.height)
        var zoomedJapanese = emptyList<ComicBlock>()
        val page = readComicPage(source, bitmap.width, bitmap.height, detailed, stats, fullPage = includeEdges,
            columnDivider = bitmap::hasComicDivider,
            recoverSmall = { language, lines, blocks ->
                val areas = bitmap.smallAreas(lines, blocks)
                val mixed = blocks.any { scriptOf(it.text) == "en" }
                val recovered = mutableListOf<ComicBlock>()
                for ((area, hint) in areas) {
                    val model = when {
                        source != "auto" -> language
                        hint != null -> comicLanguage(hint.text, language == "ja", false) ?: language
                        mixed && area.width() > area.height() -> "en"
                        else -> language
                    }
                    stats.recoveryAreas++
                    recovered += readArea(bitmap, area, model, stats)
                }
                recovered
            }) { language, enlarged ->
            if (!enlarged) {
                val lines = recognize(bitmap, bitmap, null, language, stats)
                if (language == "ja") verifyColumns(bitmap, lines, stats) else lines
            } else {
                val zoom = readStrips(bitmap, language, stats)
                if (checkRuby && language == "ja") zoomedJapanese = zoom
                if (!detailed) zoom else zoom + readReduced(bitmap, language, stats)
            }
        }
        val result = if (page.size == 1 && zoomedJapanese.isNotEmpty()) {
            listOf(checkVerticalReading(bitmap, page.single(), zoomedJapanese, stats))
        } else page
        lastRead = stats
        result
    }

    // A vertical run can lose a stop or confuse one square kanji. Re-tile
    // neighbouring columns upright into a single small image. Never use its
    // coordinates, or accept a new reading that also changes the kana.
    private suspend fun verifyColumns(
        page: Bitmap, lines: List<ComicBlock>, stats: ComicReadStats,
    ): List<ComicBlock> {
        val candidates = lines.filter { line ->
            val w = line.right - line.left
            w >= 12 && line.bottom - line.top > 2 * w && !line.hasFurigana &&
                line.text.length in 3..14 && (scriptOf(line.text) == "ja" || line.text.last() in ")）") &&
                line.text.all { it in 'ぁ'..'ヿ' || it in '㐀'..'鿿' || it in 'A'..'Z' || it in "|！!。.?？)） " } &&
                line.text.count { it in 'A'..'Z' || it == '|' } <= 1
        }
        val columns = candidates.filter { a ->
            candidates.any { b ->
                a !== b && a.dark == b.dark && kotlin.math.abs(a.top - b.top) < a.right - a.left &&
                    kotlin.math.abs(a.left - b.left) in 1..3 * (a.right - a.left)
            }
        }.take(8)
        if (columns.size < 2) return lines
        val row = 112
        val tile = 76
        val ribbon = Bitmap.createBitmap((columns.maxOf { it.text.length } + 3) * tile,
            columns.size * row, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(ribbon)
            val brush = Paint(Paint.FILTER_BITMAP_FLAG)
            for ((index, line) in columns.withIndex()) {
                val y = index * row
                brush.color = if (line.dark) Color.BLACK else Color.WHITE
                canvas.drawRect(0f, y.toFloat(), ribbon.width.toFloat(), (y + row).toFloat(), brush)
                val w = line.right - line.left
                val h = line.bottom - line.top
                val compact = line.text.replace(" ", "")
                val body = compact.takeWhile { it.isLetter() || it == '|' }
                val count = body.length + when {
                    compact.last() in ")）" -> 2
                    body != compact || h > body.length * w * 1.32f -> 1
                    else -> 0
                }
                if (count < 3 || h.toFloat() / (count * w) !in .8f..1.55f) continue
                // Center the cells on ink rather than the recognizer's uneven margins.
                val gap = maxOf(w / 10, (h / count - w) / 2 + 3)
                fun ink(y: Int) = (maxOf(0, line.left) until minOf(page.width, line.right) step 2).any {
                    (Color.green(page.getPixel(it, y)) > 128) == line.dark
                }
                val range = maxOf(0, line.top) until minOf(page.height, line.bottom)
                val top = range.firstOrNull(::ink) ?: continue
                val end = range.lastOrNull(::ink)!! + 1
                val pad = w / 10
                fun edge(i: Int) = (top - pad + i * (end - top + 2 * pad) / count).coerceIn(0, page.height)
                for (i in 0 until count) {
                    val src = Rect(maxOf(0, line.left - gap), edge(i), minOf(page.width, line.right + gap), edge(i + 1))
                    val x = (i + 1) * tile
                    canvas.drawBitmap(page, src, Rect(x, y + 20, x + tile, y + row - 20), brush)
                }
            }
            val rows = recognize(ribbon, ribbon, null, "ja", stats).groupBy { (it.top + it.bottom) / (2 * row) }
            val replacements = mutableMapOf<ComicBlock, ComicBlock>()
            for ((index, line) in columns.withIndex()) {
                val reading = rows[index]?.singleOrNull()?.text ?: continue
                val compact = line.text.replace(" ", "")
                val original = compact.takeWhile { it.isLetter() || it == '|' }
                val revised = reading.takeWhile(Char::isLetter)
                if (compact.last() in ")）" && reading.firstOrNull() in listOf('(', '（') &&
                    reading.last() in ")）" && reading.drop(1).dropLast(1) == original) {
                    replacements[line] = line.copy(text = reading)
                    continue
                }
                if (original.length < 2 || revised.length != original.length) continue
                val changes = original.indices.filter { original[it] != revised[it] }
                if (changes.size > 1 || changes.any {
                    val old = original[it]
                    val new = revised[it]
                    old in NEGATIONS || new in NEGATIONS || new !in '㐀'..'鿿' ||
                        (old !in '㐀'..'鿿' && !((old in 'A'..'Z' || old == '|') && original.length >= 3))
                }) continue
                val mark = reading.drop(revised.length)
                val suffix = compact.drop(original.length)
                val stop = if (mark in listOf("!", "！", "?", "？") &&
                    (suffix.isEmpty() || suffix == "$mark.")) mark else suffix
                replacements[line] = line.copy(text = revised + stop)
            }
            return lines.map { replacements[it] ?: it }
        } finally { ribbon.recycle() }
    }

    // On a manual reread only, a small kana immediately to the right can
    // change how the model reads the base kanji. Check one isolated column
    // only if the two resolutions already disagreed at exactly one glyph.
    private suspend fun checkVerticalReading(
        bitmap: Bitmap, body: ComicBlock, zoom: List<ComicBlock>, stats: ComicReadStats,
    ): ComicBlock {
        val disputed = zoom.mapNotNull(body::disputedRubyGlyph).singleOrNull() ?: return body
        val edge = body.right + maxOf(2, (body.right - body.left) / 8)
        if (edge >= bitmap.width) return body
        val isolated = readArea(bitmap, Rect(0, 0, edge, bitmap.height), "ja", stats)
        val line = groupComicText("ja", bitmap.width, bitmap.height, isolated,
            fullPage = true, primaryEnlarged = true).singleOrNull() ?: return body
        return if (!line.hasFurigana && body.disputedRubyGlyph(line) == disputed) {
            body.copy(text = line.text)
        } else body
    }

    // A manual reread also fits oversized lettering into one view across strip seams.
    // Only large boxes can contribute, so this pass cannot add small background noise.
    private suspend fun readReduced(bitmap: Bitmap, language: String, stats: ComicReadStats): List<ComicBlock> {
        currentCoroutineContext().ensureActive()
        if (minOf(bitmap.width, bitmap.height) < 320) return emptyList()
        val reduced = Bitmap.createScaledBitmap(bitmap, bitmap.width / 2, bitmap.height / 2, true)
        return try {
            recognize(reduced, reduced, null, language, stats).filter {
                minOf(it.right - it.left, it.bottom - it.top) >= 32
            }.map {
                it.copy(left = it.left * 2, top = it.top * 2, right = it.right * 2, bottom = it.bottom * 2)
            }
        } finally {
            reduced.recycle()
        }
    }

    private suspend fun readArea(
        bitmap: Bitmap, area: Rect, language: String, stats: ComicReadStats,
    ): List<ComicBlock> {
        currentCoroutineContext().ensureActive()
        val zoom = Bitmap.createBitmap(area.width() * 2, area.height() * 2, Bitmap.Config.ARGB_8888)
        try {
            Canvas(zoom).drawBitmap(bitmap, area, Rect(0, 0, zoom.width, zoom.height), Paint(Paint.FILTER_BITMAP_FLAG))
            return recognize(zoom, bitmap, area, language, stats)
        } finally {
            zoom.recycle()
        }
    }

    private suspend fun readStrips(bitmap: Bitmap, language: String, stats: ComicReadStats): List<ComicBlock> {
        val width = bitmap.width
        val height = bitmap.height

        // A manual retry also looks for small lettering on partially successful pages.
        // Only one enlarged, overlapping strip is kept in memory at a time.
        val length = maxOf(width, height)
        val count = (length + 959) / 960
        val lines = mutableListOf<ComicBlock>()
        for (index in 0 until count) {
            currentCoroutineContext().ensureActive()
            val start = maxOf(0, length * index / count - 64)
            val end = minOf(length, length * (index + 1) / count + 64)
            val area = if (height >= width) Rect(0, start, width, end) else Rect(start, 0, end, height)
            lines += readArea(bitmap, area, language, stats)
        }
        return lines
    }

    private suspend fun recognize(
        input: Bitmap, original: Bitmap, area: Rect?, language: String, stats: ComicReadStats,
    ): List<ComicBlock> {
        currentCoroutineContext().ensureActive()
        val recognizer = recognizer(language)
        currentCoroutineContext().ensureActive()
        // InputImage borrows the caller's bitmap. Even on cancellation, wait for
        // ML Kit to finish using its pixels before the caller can recycle it.
        val result = suspendCoroutine<Text> { continuation ->
            stats.recognizerCalls++
            recognizer.process(InputImage.fromBitmap(input, 0)).addOnCompleteListener(direct) { task ->
                if (task.isSuccessful) continuation.resume(task.result)
                else continuation.resumeWithException(task.exception ?: CancellationException("OCR cancelled"))
            }
        }
        currentCoroutineContext().ensureActive()
        return result.textBlocks.asSequence().flatMap { it.lines.asSequence() }
            .mapNotNull { line ->
                val raw = line.boundingBox ?: return@mapNotNull null
                val box = if (area == null) raw else {
                    // Ignore text clipped by an internal seam. The adjacent strip has the overlap.
                    if ((area.top > 0 && raw.top <= 2) || (area.left > 0 && raw.left <= 2) ||
                        (area.bottom < original.height && raw.bottom >= input.height - 2) ||
                        (area.right < original.width && raw.right >= input.width - 2)) return@mapNotNull null
                    Rect(area.left + raw.left / 2, area.top + raw.top / 2,
                        area.left + (raw.right + 1) / 2, area.top + (raw.bottom + 1) / 2)
                }
                // Latin OCR can report the inset of the first glyph rather than its left edge.
                // Include its side bearings in the backdrop without joining the adjacent bubble.
                val bleed = if (language == "en") box.height() / 3 else 0
                val block = ComicBlock(line.text, box.left - bleed, box.top, box.right + bleed,
                    box.bottom, original.isDark(box))
                if (language == "ja" && block.text.any { it in '\u3400'..'\u9fff' } && scriptOf(block.text) == "ja") {
                    block.separateRuby(line)
                } else block
            }.toList()
    }

    // Compare positions in the recognizer's own coordinate space. Only the
    // enclosing line's box is mapped back to the original frame.
    private fun ComicBlock.separateRuby(line: Text.Line): ComicBlock {
        fun part(value: String, rect: Rect) = ComicBlock(value, rect.left, rect.top, rect.right, rect.bottom)
        val elements = line.elements
        val words = elements.mapNotNull { token -> token.boundingBox?.let { part(token.text, it) } }
        val result = withoutInlineFurigana(words)
        if (result.hasFurigana) return result
        val symbols = elements.flatMap { it.symbols }.mapNotNull { glyph ->
            glyph.boundingBox?.let { part(glyph.text, it) }
        }
        return withoutInlineFurigana(symbols)
    }

    @Synchronized
    override fun close() {
        closed = true
        recognizers.values.forEach { it.close() }
        recognizers.clear()
    }
}

/** Sample the majority tone, including the gaps around the glyphs, without copying the frame. */
private fun Bitmap.isDark(box: Rect): Boolean {
    if (config == Bitmap.Config.HARDWARE || box.isEmpty) return false
    var dark = 0
    for (row in 0..4) {
        val y = (box.top + (box.height() - 1) * row / 4).coerceIn(0, height - 1)
        for (column in 0..6) {
            val x = (box.left + (box.width() - 1) * column / 6).coerceIn(0, width - 1)
            val pixel = getPixel(x, y)
            if (Color.red(pixel) * 3 + Color.green(pixel) * 6 + Color.blue(pixel) < 1280) dark++
        }
    }
    return dark > 17
}

internal data class SmallArea(val bounds: Rect, val hint: ComicBlock?)

/** Prefer rejected small lines, then look for strokes between quiet margins.
 * Keep only three scan lines in memory. Pixels never supply text for a request. */
internal suspend fun Bitmap.smallAreas(lines: List<ComicBlock>, blocks: List<ComicBlock>): List<SmallArea> {
    val areas = mutableListOf<SmallArea>()
    fun offer(x: Int, y: Int, vertical: Boolean, hint: ComicBlock? = null): Boolean {
        // The recognizer discards text touching an internal crop seam. A known
        // line needs two source pixels of padding, except at the page edges.
        val covered = areas.any { (bounds, _) ->
            if (hint == null) bounds.contains(x, y)
            else bounds.contains(maxOf(0, hint.left - 2), maxOf(0, hint.top - 2),
                minOf(width, hint.right + 2), minOf(height, hint.bottom + 2))
        }
        if (covered) return false
        val dx = if (vertical) 96 else 256
        val dy = if (vertical) 256 else 96
        val bounds = Rect(maxOf(0, x - dx), maxOf(0, y - dy), minOf(width, x + dx), minOf(height, y + dy))
        areas += SmallArea(bounds, hint)
        return areas.size == 2
    }
    for (hint in lines) {
        if (!hint.smallCandidate(width, height) || blocks.any { it.overlapsReading(hint) }) continue
        val x = ((hint.left + hint.right) / 2).coerceIn(0, width - 1)
        val y = ((hint.top + hint.bottom) / 2).coerceIn(0, height - 1)
        if (offer(x, y, hint.bottom - hint.top > hint.right - hint.left, hint)) return areas
    }
    if (width < 80 || height < 80 || config == Bitmap.Config.HARDWARE) return areas
    val span = maxOf(width, height)
    val before = IntArray(span)
    val middle = IntArray(span)
    val after = IntArray(span)
    val edge = minOf(width, height) / 16
    for (vertical in listOf(false, true)) {
        val length = if (vertical) height else width
        val limit = if (vertical) width else height
        fun line(position: Int, buffer: IntArray) {
            if (vertical) getPixels(buffer, 0, 1, position, 0, 1, length)
            else getPixels(buffer, 0, length, 0, position, length, 1)
        }
        val inset = if (vertical) 12 else maxOf(edge, 12)
        for (row in inset until limit - inset step 4) {
            currentCoroutineContext().ensureActive()
            line(row - 12, before)
            line(row, middle)
            line(row + 12, after)
            var transitions = 0
            var first = 0
            var last = 0
            for (i in 1 until length) {
                val contrast = kotlin.math.abs(Color.green(middle[i]) - Color.green(middle[i - 1]))
                // Faint strokes on light or dark paper need much quieter margins
                // than black print. Reject texture instead of scanning more windows.
                val margin = if (contrast in 36..61) 12 else 45
                if (i - last > 9 || kotlin.math.abs(Color.green(before[i]) - Color.green(after[i])) > margin ||
                    kotlin.math.abs(Color.green(before[i]) - Color.green(before[i - 1])) > margin ||
                    kotlin.math.abs(Color.green(after[i]) - Color.green(after[i - 1])) > margin) {
                    transitions = 0
                }
                if (contrast < 36) continue
                if (transitions++ == 0) first = i
                last = i
                if (transitions < 9 || i - first < 16) continue
                val along = (first + last) / 2
                val x = if (vertical) row else along
                val y = if (vertical) along else row
                if (y in edge until height - edge && blocks.none {
                    x in it.left - 6..it.right + 6 && y in it.top - 6..it.bottom + 6
                } && offer(x, y, vertical)) return areas
                transitions = 0
            }
        }
    }
    return areas
}

/** Sample the gap between columns for a border, ignoring occasional ruby marks. */
internal fun Bitmap.hasComicDivider(right: ComicBlock, left: ComicBlock): Boolean {
    val gap = right.left - left.right
    if (gap <= 2) return false
    val top = maxOf(right.top, left.top)
    val bottom = minOf(right.bottom, left.bottom)
    val inset = gap / 8
    var hits = 0
    for (i in 1..7) {
        val y = (top + (bottom - top) * i / 8).coerceIn(0, height - 1)
        for (x in (left.right + inset).coerceAtLeast(0) until (right.left - inset).coerceAtMost(width)) {
            val color = getPixel(x, y)
            val luma = Color.red(color) + 2 * Color.green(color) + Color.blue(color)
            if (if (right.dark) luma > 4 * 175 else luma < 4 * 100) {
                if (++hits >= 6) return true
                break
            }
        }
    }
    return false
}
