package com.charles.livecaptionn.comic

import com.charles.livecaptionn.settings.RecognitionLanguages
import java.text.Normalizer

private val spaces = Regex("""[\s\p{Z}]+""")
private val formatting = Regex("""[\p{Cf}\p{Cc}]""")
private val hangul = Regex("[\u1100-\u11ff\u3130-\u318f\uac00-\ud7af]")
private val chrome = Regex(
    """(?i)(?:[ap]m)?\d{1,2}[:：.]\d\d(?:[ap]m)?|(?:[345]g\+?|lte|volte|wi-?fi)(?:\d{1,3}%)?""" +
        """|settings|menu|home|(?:previous|next)(?:page|chapter)?|subscribe|share|comments?|signin|login""" +
        """|設定|メニュー|次の話|前の話|ログイン|目录|目錄|设置|下一章|上一章|登录"""
)
private val readerCounter = Regex("""(?i)(?:(?:タブ|タップ|ドラッグ|拡大|縮小|tap|drag|zoom)\d+){2,}|(?:page|p|第)?\d+(?:/|／|of)\d+(?:ページ|页|頁)?""")
private val links = Regex("""(?i)https?://|www\.|\w+\.(?:com|net|org|jp|cn)\b|\S+@\S+\.\S+""")

/** Counters only, scoped to one read. No image, text, location or persistent logging. */
internal class ComicReadStats {
    var lines = 0
    var small = 0
    var excluded = 0
    var enlarged = false
    var balloons = 0
    var recoveryAreas = 0
    var recognizerCalls = 0
    val acceptedLines get() = lines - small - excluded
}

private const val AUTO = RecognitionLanguages.AUTO

internal fun groupComicText(
    source: String,
    width: Int,
    height: Int,
    lines: List<ComicBlock>,
    extraLines: List<ComicBlock> = emptyList(),
    stats: ComicReadStats? = null,
    enlarged: Boolean = false,
    fullPage: Boolean = false,
    primaryEnlarged: Boolean = false,
    columnDivider: (ComicBlock, ComicBlock) -> Boolean = { _, _ -> false },
): List<ComicBlock> {
    if (width <= 0 || height <= 0) return emptyList()
    // Count the final set of candidates once, even if a specialist pass ran.
    stats?.apply {
        this.lines = 0
        small = 0
        excluded = 0
    }
    // A tiny pronunciation may fall below the dialogue size threshold, but still
    // identify a kanji-only line as Japanese. Look across normal and zoomed reads.
    val ruby = if (source == AUTO || source == "ja") {
        furiganaPairs(if (extraLines.isEmpty()) lines else lines + extraLines)
    } else emptyMap()
    val annotated = ruby.values.toSet()
    fun clean(input: List<ComicBlock>, zoom: Boolean): List<ComicBlock> = input.mapNotNull { line ->
        val block = if (line in ruby) null else line.cleaned(source, width, height, zoom, fullPage)
        if (stats != null) {
            stats.lines++
            if (block == null) {
                if (minOf(line.width, line.height) < minimumSide(width, height)) stats.small++
                else stats.excluded++
            }
        }
        if (annotated.any { it.dark == line.dark && it.containsReading(line) }) {
            block?.copy(hasFurigana = true)
        } else block
    }
    val regular = clean(lines, primaryEnlarged)
    val enlargedLines = clean(extraLines, enlarged)
    val extra = (if (source == AUTO) enlargedLines.withoutKanaConflicts(regular) else enlargedLines)
        .sortedByDescending { it.text.length }
    val candidates = mergeComicReadings(regular, extra, preferComplete = true).sortedByDescending { it.text.length }
    val distinct = mutableListOf<ComicBlock>()
    for (line in candidates) {
        if (distinct.none { it.containsReading(line) }) distinct += line
    }
    // Classify each line once. Keep embedded names and acronyms in the surrounding sentence.
    val result = if (source == AUTO) {
        val (latin, cjk) = distinct.partition { scriptOf(it.text) == "en" }
        cjk.balloons("ja", separateLanguages = true, columnDivider) + latin.balloons("en")
    } else distinct.balloons(source, columnDivider = columnDivider)
    return result.map { block ->
        val text = block.text.trimComicParentheses()
        if (text == block.text) block else block.copy(text = text)
    }.filterNot { isPrivateOrChrome(it.text) }.sortedBy { it.top }.also {
        stats?.balloons = it.size
    }
}

private fun List<ComicBlock>.balloons(
    source: String, separateLanguages: Boolean = false,
    columnDivider: (ComicBlock, ComicBlock) -> Boolean = { _, _ -> false },
): List<ComicBlock> {
    // A single CJK character can be a fragment of either writing direction. Try a
    // column first, then pass unpaired square characters back to horizontal rows.
    val (upright, wide) = partition { source != "en" && it.height >= it.width * .8f }
    val runs = upright.joinAdjacent(Join.DOWN_COLUMN)
    val (columns, singles) = runs.partition { run ->
        run.isTall || runs.any { neighbor ->
            neighbor.isTall && (Join.COLUMNS.adjacent(neighbor, run) || Join.COLUMNS.adjacent(run, neighbor))
        }
    }
    val separator = if (source == "en") " " else ""
    val rows = (wide + singles).joinAdjacent(Join.ACROSS_ROW, separator)
    val balloons = columns.joinAdjacent(Join.COLUMNS, separateLanguages = separateLanguages, divider = columnDivider) +
        rows.joinAdjacent(Join.ROWS, separator, separateLanguages)
    return balloons.sortedBy { it.top }.filter { block ->
        val letters = block.text.count { it.matchesSource(source) || it.matchesSource("en") }
        val single = source != "en" && block.text.length == 1 && letters == 1 &&
            minOf(block.width, block.height) >= 16 && maxOf(block.width, block.height) <= 2 * minOf(block.width, block.height)
        (single || letters >= 2 || block.text.any { it in "?!？！…" }) && letters * 4 >= block.text.length
    }
}

private val ComicBlock.width get() = right - left
private val ComicBlock.height get() = bottom - top
private val ComicBlock.isTall get() = height > width * 1.3f

/** Remove only parts whose boxes and order account for the full original line. */
internal fun ComicBlock.withoutInlineFurigana(parts: List<ComicBlock>): ComicBlock {
    if (parts.size < 2 || isPrivateOrChrome(text)) return this
    val ruby = furiganaPairs(parts, inline = true)
    if (ruby.isEmpty()) return this
    val original = text.filterNot(Char::isWhitespace)
    if (parts.joinToString("") { it.text }.filterNot(Char::isWhitespace) != original) return this
    val omit = BooleanArray(original.length)
    var index = 0
    for (part in parts) {
        val end = index + part.text.count { !it.isWhitespace() }
        if (part in ruby) omit.fill(true, index, end)
        index = end
    }
    index = 0
    val body = text.filter { it.isWhitespace() || !omit[index++] }
    return copy(text = body, hasFurigana = true)
}

private fun furiganaPairs(
    parts: List<ComicBlock>, inline: Boolean = false,
): Map<ComicBlock, ComicBlock> {
    if (parts.size < 2) return emptyMap()
    val bases = parts.filter { part ->
        part.text.any { it.matchesSource("zh") } && !part.text.hasChineseCue()
    }
    if (bases.isEmpty()) return emptyMap()
    val runs = if (inline) {
        bases.joinAdjacent(Join.DOWN_COLUMN).joinAdjacent(Join.ACROSS_ROW)
    } else {
        // ML Kit can split the base into individual characters while keeping
        // one reading across the entire name. Compare against both geometries.
        val glyphs = bases.filter { it.text.trim().length == 1 }
        if (glyphs.size < 2) bases else bases +
            glyphs.joinAdjacent(Join.DOWN_COLUMN).filter { it.text.length > 1 } +
            glyphs.joinAdjacent(Join.ACROSS_ROW).filter { it.text.length > 1 }
    }
    val pairs = mutableMapOf<ComicBlock, ComicBlock>()
    for (part in parts) {
        val kana = part.text.filterNot(Char::isWhitespace)
        if (kana.all { it == 'ー' } ||
            !kana.all { (it.matchesSource("ja") && !it.matchesSource("zh")) || it == 'ー' }) continue
        val single = !inline && kana.length == 1
        val body = runs.firstOrNull { base ->
            // A lone square ideograph gives no reading direction. A smaller kana
            // to its right can be an ending (来た), not an annotation. Require
            // a continuation in the same column/row before dropping one glyph.
            fun supported(vertical: Boolean): Boolean {
                if (kana.length > 1 || base.text.trim().length > 1) return true
                return inline && parts.any { next ->
                    next !== part && next !== base && if (vertical) {
                        next.top - base.bottom in -base.height / 4..base.height / 2 &&
                            minOf(next.right, base.right) - maxOf(next.left, base.left) >= base.width * .65f
                    } else {
                        next.left - base.right in -base.width / 4..base.width / 2 &&
                            minOf(next.bottom, base.bottom) - maxOf(next.top, base.top) >= base.height * .65f
                    }
                }
            }
            (part.isReadingOf(base, vertical = true, single) && supported(true)) ||
                (part.isReadingOf(base, vertical = false, single) && supported(false))
        }
        if (body != null) pairs[part] = body
    }
    return pairs
}

/** Ruby sits just above a horizontal run or just right of a vertical one. */
private fun ComicBlock.isReadingOf(body: ComicBlock, vertical: Boolean, single: Boolean): Boolean {
    if (dark != body.dark) return false
    val size = if (vertical) body.width else body.height
    val thickness = if (vertical) width else height
    val gap = if (vertical) left - body.right else body.top - bottom
    if (size < 12 || thickness < maxOf(4f, size * .15f) || thickness > size * .54f ||
        gap < -size * .1f || gap > size * .32f) return false
    val length = if (vertical) body.height else body.width
    val span = if (vertical) height else width
    if (length < size * .7f || span < thickness * .6f) return false
    val start = if (vertical) top - body.top else left - body.left
    val end = start + span
    // Restrict the projection to the kanji run. A neighbouring kana ending,
    // or a small line over that ending, is part of the original dialogue.
    val base = body.text.filterNot(Char::isWhitespace)
    val position = (start + end) * .5f * base.length / length
    val center = position.toInt()
    if (base.getOrNull(center)?.matchesSource("zh") != true) return false
    // An isolated small reaction needs stronger evidence than a glyph in the same OCR line.
    if (single && (gap > size * .2f || thickness > size * .45f ||
        kotlin.math.abs(position - center - .5f) > .15f)) return false
    var first = center
    var last = center + 1
    while (first > 0 && base[first - 1].matchesSource("zh")) first--
    while (last < base.length && base[last].matchesSource("zh")) last++
    val step = length.toFloat() / base.length
    return minOf(end.toFloat(), last * step) - maxOf(start.toFloat(), first * step) >= span * .8f
}

/** Change the horizontal order within a row without letting a tall column join two rows. */
internal fun List<ComicBlock>.comicReadingOrder(rightToLeft: Boolean): List<ComicBlock> {
    if (size < 2) return this
    val byTop = sortedBy { it.top }
    val byCenter = compareBy<ComicBlock> { it.left.toLong() + it.right }
    val horizontal = if (rightToLeft) byCenter.reversed() else byCenter
    return buildList(size) {
        var start = 0
        while (start < byTop.size) {
            val first = byTop[start]
            var bottom = first.bottom
            var end = start + 1
            while (end < byTop.size) {
                val next = byTop[end]
                val overlap = minOf(bottom, next.bottom) - next.top
                if (overlap < minOf(bottom - first.top, next.height) * .5f) break
                bottom = minOf(bottom, next.bottom)
                end++
            }
            addAll(byTop.subList(start, end).sortedWith(horizontal))
            start = end
        }
    }
}

/** Choose an OCR model, never a filter for the rest of the page. */
internal fun detectComicLanguage(blocks: List<ComicBlock>): String? {
    if (blocks.any { it.hasFurigana }) return "ja"
    val scripts = blocks.mapNotNull { scriptOf(it.text) }
    return when {
        "ja" in scripts -> "ja"
        "zh" in scripts -> "zh"
        "en" in scripts -> "en"
        else -> null
    }
}

internal fun scriptOf(text: String): String? = when {
    text.any { it.matchesSource("ja") && !it.matchesSource("zh") } -> "ja"
    text.any { it.matchesSource("zh") } -> "zh"
    text.any { it.matchesSource("en") } -> "en"
    else -> null
}

// Include simplified forms that the Japanese recognizer may substitute on mixed pages.
private const val CHINESE_MARKERS = "你您这们吗么说还对过为开见听让从给问谁经该时发车边门马鸟气龙风书话电东动头长爱妳們嗎這麼"
// Traditional characters shared with Japanese only disambiguate in context.
private fun String.hasChineseCue() = any { it in CHINESE_MARKERS } || "謝謝" in this || "沒關係" in this

internal fun comicLanguage(text: String, hasKana: Boolean, previousJapanese: Boolean): String? {
    val script = scriptOf(text)
    if (script != "zh" || text.hasChineseCue()) return script
    // A single short ambiguous label can follow a confirmed Japanese page.
    return if (hasKana || previousJapanese && text.count { it.matchesSource("zh") } <= 3) "ja" else "zh"
}

private fun Char.matchesSource(source: String): Boolean = when (source) {
    "en" -> this in 'a'..'z' || this in 'A'..'Z'
    "zh" -> this in '\u3400'..'\u9fff'
    "ja" -> this in '\u3400'..'\u9fff' || this in '\u3041'..'\u3096' ||
        this in '\u30a1'..'\u30fa' || this in '\uff66'..'\uff9d'
    else -> false
}

private fun isPrivateOrChrome(text: String): Boolean {
    val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
    val compact = spaces.replace(normalized, "")
    return hangul.containsMatchIn(normalized) || chrome.matches(compact) ||
        links.containsMatchIn(normalized) || links.containsMatchIn(compact)
}

private fun minimumSide(width: Int, height: Int) = maxOf(6, minOf(width, height) / 120)

internal fun ComicBlock.smallCandidate(width: Int, height: Int) =
    minOf(this.width, this.height) in 5..maxOf(12, minimumSide(width, height) + 2) &&
        maxOf(this.width, this.height) >= 15 && top >= minOf(width, height) / 16 &&
        bottom <= height - 2 && !isPrivateOrChrome(text) && scriptOf(text) != null

internal fun ComicBlock.cleaned(
    source: String, frameWidth: Int, frameHeight: Int, zoom: Boolean, fullPage: Boolean = false,
): ComicBlock? {
    val shortEdge = minOf(frameWidth, frameHeight)
    val box = copy(
        left = left.coerceIn(0, frameWidth), right = right.coerceIn(0, frameWidth),
        top = top.coerceIn(0, frameHeight), bottom = bottom.coerceIn(0, frameHeight)
    )
    // Enlarged OCR boxes have already been mapped back into the original frame.
    val minimum = minimumSide(frameWidth, frameHeight)
    if (minOf(box.width, box.height) < (if (zoom) maxOf(5, (minimum + 1) / 2) else minimum)) return null
    // Skip clipped dialogue and the reader's page/gesture counters.
    if (!fullPage && (box.top < shortEdge / 16 || box.bottom > frameHeight - 2 ||
        box.bottom <= shortEdge / 12 || box.top >= frameHeight - shortEdge / 16)) return null
    val ascii = if (text.any { it in 'Ａ'..'Ｚ' || it in 'ａ'..'ｚ' }) buildString {
        for (c in text) append(if (c in 'Ａ'..'Ｚ' || c in 'ａ'..'ｚ') c - 0xfee0 else c)
    } else text
    val spaced = formatting.replace(spaces.replace(ascii, " "), "").trim()
    // In an image "GO HOME" can arrive as two words. Defer only that ambiguous
    // word until grouping. A standalone HOME still fails the final chrome check.
    val homeFragment = fullPage && spaced.equals("home", ignoreCase = true)
    if (spaced.isEmpty() || (!homeFragment && isPrivateOrChrome(spaced))) return null
    val clean = if (source == "en") spaced else spaced.filterIndexed { i, c ->
        c != ' ' || spaced[i - 1].matchesSource("en") || spaced[i + 1].matchesSource("en")
    }
    if (box.top >= frameHeight * .87 && readerCounter.matches(clean.replace(" ", ""))) return null
    val punctuation = source != "en" && clean.length <= 3 && clean.all { it in "?!？！…。、" }
    if (!punctuation && (if (source == AUTO) scriptOf(clean) == null else clean.none { it.matchesSource(source) })) {
        return null
    }
    return box.copy(text = clean)
}

private val number = Regex("""[+\-−]?\p{Nd}+(?:[.,:，．：/]\p{Nd}+)*""")

private fun String.keepsNumbersFrom(old: String): Boolean {
    if (old.none(Char::isDigit)) return true
    fun values(text: String) = number.findAll(text).map { it.value }.toList()
    return values(this) == values(old)
}

internal const val NEGATIONS = "不沒没無无勿別别非"

/** Allow Latin spacing fixes and Han spelling corrections without dropping a clause. */
internal fun ComicBlock.keepsDialogue(old: ComicBlock, language: String): Boolean {
    if (!text.keepsNumbersFrom(old.text)) return false
    // A second model may mistake just one half of an aside for a kanji.
    fun String.enclosed() = length >= 2 && first() in "(（" && last() in ")）"
    if (old.text.enclosed() && !text.enclosed()) return false
    val before = old.text.filter(Char::isLetterOrDigit)
    val after = text.filter(Char::isLetterOrDigit)
    if (language == "en") return after.contains(before, ignoreCase = true)
    return after.length >= before.length && before.none { it in NEGATIONS && it !in after }
}

/** Two reads can disagree on spelling. Match by location, never text alone. */
internal fun mergeComicReadings(primary: List<ComicBlock>, extra: List<ComicBlock>, preferComplete: Boolean = false): List<ComicBlock> {
    if (extra.isEmpty()) return primary
    val combined = primary.toMutableList()
    for (block in extra) {
        val index = combined.indexOfFirst { it.overlapsReading(block) }
        if (index < 0) {
            combined.add(block)
        } else if (preferComplete) {
            val old = combined[index]
            if (old.text == block.text && block.hasFurigana && !old.hasFurigana) {
                combined[index] = old.copy(hasFurigana = true)
                continue
            }
            // Never replace a translation based on length. This only compares OCR lines.
            // A cropped Han-only reading may gain kana or an English name on enlargement.
            if (block.text.length > old.text.length && block.text.contains(old.text, ignoreCase = true) &&
                block.text.keepsNumbersFrom(old.text) && (!old.hasFurigana || block.hasFurigana) &&
                old.dark == block.dark && (old.text.length > 1 || scriptOf(old.text) != "en")) {
                combined[index] = block
            }
        }
    }
    return combined.sortedBy { it.top }
}

/** Apply the same rule to specialist scans and enlarged crops in original coordinates. */
internal fun List<ComicBlock>.withoutKanaConflicts(primary: List<ComicBlock>): List<ComicBlock> {
    if (isEmpty()) return this
    val japanese = primary.filter { it.hasFurigana || scriptOf(it.text) == "ja" }
    if (japanese.isEmpty()) return this
    return filterNot { alternative ->
        !alternative.hasFurigana && scriptOf(alternative.text) != "ja" &&
            japanese.any { it.sharesLineArea(alternative) }
    }
}

/** Both boxes must cover most of each other. A fragment inside a larger line is not enough. */
private fun ComicBlock.sharesLineArea(other: ComicBlock): Boolean {
    val w = minOf(right, other.right) - maxOf(left, other.left)
    val h = minOf(bottom, other.bottom) - maxOf(top, other.top)
    return w > 0 && h > 0 && w * h >= .6f * maxOf(width * height, other.width * other.height)
}

internal fun ComicBlock.overlapsReading(other: ComicBlock): Boolean {
    val w = minOf(right, other.right) - maxOf(left, other.left)
    val h = minOf(bottom, other.bottom) - maxOf(top, other.top)
    return w > 0 && h > 0 && w * h >= .75f * minOf(width * height, other.width * other.height)
}

/** A different Han glyph in an otherwise identical vertical reading. */
internal fun ComicBlock.disputedRubyGlyph(other: ComicBlock): Int? {
    if (!hasFurigana || !isTall || !other.isTall || dark != other.dark || !sharesLineArea(other) ||
        text.length < 2 || text.length != other.text.length) return null
    val i = text.indices.singleOrNull { text[it] != other.text[it] } ?: return null
    return i.takeIf { text[i].matchesSource("zh") && other.text[i].matchesSource("zh") &&
        text[i] !in NEGATIONS && other.text[i] !in NEGATIONS }
}

private fun ComicBlock.containsReading(other: ComicBlock): Boolean {
    if (overlapsReading(other)) return text.contains(other.text, ignoreCase = true)
    // A second detection of one vertical kanji sometimes includes the ruby
    // to its right. Only relax the overlap at that character's own position.
    if (!hasFurigana || !isTall || text.length < 2 || dark != other.dark ||
        other.text.length != 1 || !other.text[0].matchesSource("zh") ||
        other.top < top || other.bottom > bottom || other.right <= right ||
        right - maxOf(left, other.left) < other.width * (2f / 3f)) return false
    val center = (other.top + other.bottom) / 2
    val slot = (center - top) * text.length / height
    return text.getOrNull(slot) == other.text[0]
}

// Distances scale with the shorter font dimension. Compare consecutive lines,
// never the accumulated union, so a long row cannot pull in another balloon.
private enum class Join { DOWN_COLUMN, ACROSS_ROW, COLUMNS, ROWS }

private fun Join.adjacent(a: ComicBlock, b: ComicBlock): Boolean {
    val vertical = this == Join.DOWN_COLUMN || this == Join.COLUMNS
    val down = this == Join.DOWN_COLUMN || this == Join.ROWS
    val sizeA = if (vertical) a.width else a.height
    val sizeB = if (vertical) b.width else b.height
    val size = minOf(sizeA, sizeB)
    val fragment = (this == Join.DOWN_COLUMN || this == Join.ACROSS_ROW) &&
        a.text.length == 1 && b.text.length == 1 && a.text[0].matchesSource("ja") && b.text[0].matchesSource("ja")
    val limit = if (fragment) 2.6f else 1.8f
    if (maxOf(sizeA, sizeB) > size * limit || a.dark != b.dark) return false
    val gap = when (this) {
        Join.COLUMNS -> a.left - b.right
        Join.ACROSS_ROW -> b.left - a.right
        else -> b.top - a.bottom
    }
    // A deferred HOME may touch the previous word because Latin OCR pads both boxes.
    val maxOverlap = if (this == Join.ACROSS_ROW && b.text.equals("home", ignoreCase = true)) {
        a.height / 3 + b.height / 3
    } else size / 4
    // Only relax spacing for aligned Japanese columns, not ruby or horizontal text.
    val maxGap = when {
        fragment -> .5f
        this == Join.COLUMNS && a.isTall && b.isTall &&
            (scriptOf(a.text) == "ja" || scriptOf(b.text) == "ja") &&
            kotlin.math.abs(a.top - b.top) <= size -> 1.6f
        else -> .8f
    }
    if (gap < -maxOverlap || gap > size * maxGap) return false
    val overlap = if (down) minOf(a.right, b.right) - maxOf(a.left, b.left)
        else minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
    val length = if (down) minOf(a.width, b.width) else minOf(a.height, b.height)
    // A handwritten glyph can drift sideways between two upright runs.
    // Require close spacing and similar widths before relaxing alignment.
    if (this == Join.DOWN_COLUMN && (a.isTall || b.isTall) &&
        (a.text.length == 1 || b.text.length == 1) && gap in 0..size / 4 &&
        maxOf(sizeA, sizeB) <= size * 1.2f && overlap >= length * .55f) return true
    return overlap >= length * if (this == Join.COLUMNS || this == Join.ROWS) .4f else .65f
}

private fun ComicBlock.conflictsWith(other: ComicBlock): Boolean {
    fun ComicBlock.isJapanese() = hasFurigana || scriptOf(text) == "ja"
    fun ComicBlock.isChinese() = !hasFurigana && scriptOf(text) == "zh" && text.hasChineseCue()
    return isJapanese() && other.isChinese() || isChinese() && other.isJapanese()
}

private fun List<ComicBlock>.joinAdjacent(
    join: Join, separator: String = "", separateLanguages: Boolean = false,
    divider: (ComicBlock, ComicBlock) -> Boolean = { _, _ -> false },
): List<ComicBlock> {
    val ordered = sortedBy {
        when (join) {
            Join.COLUMNS -> -it.right
            Join.ACROSS_ROW -> it.left
            else -> it.top
        }
    }
    val groups = mutableListOf<MutableList<ComicBlock>>()
    for (line in ordered) {
        val group = groups.lastOrNull {
            join.adjacent(it.last(), line) && (!separateLanguages || it.none { prior -> prior.conflictsWith(line) }) &&
                (join != Join.COLUMNS || (it.all { prior ->
                    minOf(prior.bottom, line.bottom) - maxOf(prior.top, line.top) >= .4f * minOf(prior.height, line.height)
                } && !divider(it.last(), line)))
        }
        if (group == null) groups.add(mutableListOf(line)) else group.add(line)
    }
    return groups.map { group ->
        if (group.size == 1) group.first() else ComicBlock(
            text = group.joinToString(separator) { it.text },
            left = group.minOf { it.left }, top = group.minOf { it.top },
            right = group.maxOf { it.right }, bottom = group.maxOf { it.bottom },
            dark = group.first().dark,
            hasFurigana = group.any { it.hasFurigana },
            verticalColumns = join == Join.COLUMNS,
        )
    }
}
