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
): List<ComicBlock> {
    if (width <= 0 || height <= 0) return emptyList()
    // Count the final set of candidates once, even if a specialist pass ran.
    stats?.apply {
        this.lines = 0
        small = 0
        excluded = 0
    }
    fun clean(input: List<ComicBlock>, zoom: Boolean): List<ComicBlock> = input.mapNotNull { line ->
        val block = line.cleaned(source, width, height, zoom, fullPage)
        if (stats != null) {
            stats.lines++
            if (block == null) {
                if (minOf(line.width, line.height) < minimumSide(width, height)) stats.small++
                else stats.excluded++
            }
        }
        block
    }
    val regular = clean(lines, false)
    val extra = clean(extraLines, enlarged).sortedByDescending { it.text.length }
    val candidates = mergeComicReadings(regular, extra, preferComplete = true).sortedByDescending { it.text.length }
    val distinct = mutableListOf<ComicBlock>()
    for (line in candidates) {
        if (distinct.none { it.containsReading(line) }) distinct += line
    }
    // Classify each line once. Keep embedded names and acronyms in the surrounding sentence.
    val result = if (source == AUTO) {
        val (latin, cjk) = distinct.partition { scriptOf(it.text) == "en" }
        cjk.balloons("ja") + latin.balloons("en")
    } else distinct.balloons(source)
    return result.filterNot { isPrivateOrChrome(it.text) }.sortedBy { it.top }.also {
        stats?.balloons = it.size
    }
}

private fun List<ComicBlock>.balloons(source: String): List<ComicBlock> {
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
    val balloons = columns.joinAdjacent(Join.COLUMNS) + rows.joinAdjacent(Join.ROWS, separator)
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

/** Choose an OCR model, never a filter for the rest of the page. */
internal fun detectComicLanguage(blocks: List<ComicBlock>): String? {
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

private const val CHINESE_MARKERS = "你您这们吗么说还对过为开见听让从给问谁经该时发"
internal fun comicLanguage(text: String, hasKana: Boolean, previousJapanese: Boolean): String? {
    val script = scriptOf(text)
    if (script != "zh" || text.any { it in CHINESE_MARKERS }) return script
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
    if (spaced.isEmpty() || isPrivateOrChrome(spaced)) return null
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
            // Never replace a translation based on length. This only compares OCR lines.
            // A cropped Han-only reading may gain kana or an English name on enlargement.
            if (block.text.length > old.text.length && block.text.contains(old.text, ignoreCase = true) &&
                old.dark == block.dark && (old.text.length > 1 || scriptOf(old.text) != "en")) {
                combined[index] = block
            }
        }
    }
    return combined.sortedBy { it.top }
}

internal fun ComicBlock.overlapsReading(other: ComicBlock): Boolean {
    val w = minOf(right, other.right) - maxOf(left, other.left)
    val h = minOf(bottom, other.bottom) - maxOf(top, other.top)
    return w > 0 && h > 0 && w * h >= .75f * minOf(width * height, other.width * other.height)
}

private fun ComicBlock.containsReading(other: ComicBlock) =
    overlapsReading(other) && text.contains(other.text, ignoreCase = true)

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
    if (gap < -size * .25f || gap > size * (if (fragment) .5f else .8f)) return false
    val overlap = if (down) minOf(a.right, b.right) - maxOf(a.left, b.left)
        else minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
    val length = if (down) minOf(a.width, b.width) else minOf(a.height, b.height)
    return overlap >= length * if (this == Join.COLUMNS || this == Join.ROWS) .4f else .65f
}

private fun List<ComicBlock>.joinAdjacent(join: Join, separator: String = ""): List<ComicBlock> {
    val ordered = sortedBy {
        when (join) {
            Join.COLUMNS -> -it.right
            Join.ACROSS_ROW -> it.left
            else -> it.top
        }
    }
    val groups = mutableListOf<MutableList<ComicBlock>>()
    for (line in ordered) {
        val group = groups.lastOrNull { join.adjacent(it.last(), line) }
        if (group == null) groups.add(mutableListOf(line)) else group.add(line)
    }
    return groups.map { group ->
        if (group.size == 1) group.first() else ComicBlock(
            text = group.joinToString(separator) { it.text },
            left = group.minOf { it.left }, top = group.minOf { it.top },
            right = group.maxOf { it.right }, bottom = group.maxOf { it.bottom },
            dark = group.first().dark
        )
    }
}
