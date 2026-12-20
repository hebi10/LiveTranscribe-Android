package com.charles.livecaptionn.comic

private const val MAX_BLOCKS = 12
private const val MAX_BLOCK_CHARS = 180
private const val MAX_FRAME_CHARS = 1200
private val spaces = Regex("""[\s\p{Z}]+""")
private val formatting = Regex("""[\p{Cf}\p{Cc}]""")
private val hangul = Regex("[\u1100-\u11ff\u3130-\u318f\uac00-\ud7af]")
private val chrome = Regex(
    """(?i)(?:[ap]m)?\d{1,2}[:：.]\d\d(?:[ap]m)?|(?:[345]g\+?|lte|volte|wi-?fi)(?:\d{1,3}%)?""" +
        """|settings|menu|home|(?:previous|next)(?:page|chapter)?|subscribe|share|comments?|signin|login""" +
        """|設定|メニュー|次の話|前の話|ログイン|目录|目錄|设置|下一章|上一章|登录"""
)
private val links = Regex("""(?i)https?://|www\.|\w+\.(?:com|net|org|jp|cn)\b|\S+@\S+\.\S+""")

/** Input is OCR lines. Keep all output bounds in the original frame's pixel space. */
internal fun groupComicText(
    source: String,
    width: Int,
    height: Int,
    lines: List<ComicBlock>
): List<ComicBlock> {
    if (width <= 0 || height <= 0) return emptyList()
    val candidates = lines.mapNotNull { it.cleaned(source, width, height) }
        .sortedByDescending { it.text.length }
    val distinct = mutableListOf<ComicBlock>()
    for (line in candidates) {
        if (distinct.none { it.containsReading(line) }) distinct += line
    }

    // A single CJK character can be a fragment of either writing direction. Try a
    // column first, then pass unpaired square characters back to horizontal rows.
    val (upright, wide) = distinct.partition { source != "en" && it.height >= it.width * .8f }
    val runs = upright.joinAdjacent(Join.DOWN_COLUMN)
    val (columns, singles) = runs.partition { run ->
        run.isTall || runs.any { neighbor ->
            neighbor.isTall && (Join.COLUMNS.adjacent(neighbor, run) || Join.COLUMNS.adjacent(run, neighbor))
        }
    }
    val separator = if (source == "en") " " else ""
    val rows = (wide + singles).joinAdjacent(Join.ACROSS_ROW, separator)
    val balloons = columns.joinAdjacent(Join.COLUMNS) + rows.joinAdjacent(Join.ROWS, separator)
    val result = mutableListOf<ComicBlock>()
    var remaining = MAX_FRAME_CHARS
    for (block in balloons.sortedBy { it.top }) {
        if (block.text.length > minOf(MAX_BLOCK_CHARS, remaining)) continue
        val letters = block.text.count { it.matchesSource(source) }
        if (letters < 2 && block.text.none { it in "?!？！…" }) continue
        if (letters * 4 < block.text.length) continue
        result += block
        remaining -= block.text.length
        if (result.size == MAX_BLOCKS) break
    }
    return result
}

private val ComicBlock.width get() = right - left
private val ComicBlock.height get() = bottom - top
private val ComicBlock.isTall get() = height > width * 1.3f

private fun Char.matchesSource(source: String): Boolean = when (source) {
    "en" -> this in 'a'..'z' || this in 'A'..'Z'
    "zh" -> this in '\u3400'..'\u9fff'
    "ja" -> this in '\u3400'..'\u9fff' || this in '\u3041'..'\u3096' ||
        this in '\u30a1'..'\u30fa' || this in '\uff66'..'\uff9d'
    else -> false
}

private fun ComicBlock.cleaned(source: String, frameWidth: Int, frameHeight: Int): ComicBlock? {
    val shortEdge = minOf(frameWidth, frameHeight)
    val box = copy(
        left = left.coerceIn(0, frameWidth), right = right.coerceIn(0, frameWidth),
        top = top.coerceIn(0, frameHeight), bottom = bottom.coerceIn(0, frameHeight)
    )
    if (minOf(box.width, box.height) < maxOf(6, shortEdge / 120)) return null
    // Skip clipped dialogue and the reader's page/gesture counters.
    if (box.top < shortEdge / 16 || box.bottom > frameHeight - 2 ||
        box.bottom <= shortEdge / 12 || box.top >= frameHeight - shortEdge / 16) return null
    if (box.top >= frameHeight * .87 && box.width >= shortEdge / 4 &&
        (box.text.count { it.isDigit() } >= 2 || box.height * 6 < box.width)) return null
    val clean = formatting.replace(spaces.replace(text, if (source == "en") " " else ""), "").trim()
    if (clean.isEmpty() || clean.length > MAX_BLOCK_CHARS) return null
    val punctuation = source != "en" && clean.length <= 3 && clean.all { it in "?!？！…。、" }
    if (!punctuation && clean.none { it.matchesSource(source) }) return null
    if (hangul.containsMatchIn(clean) || links.containsMatchIn(clean) || chrome.matches(clean.replace(" ", ""))) {
        return null
    }
    return box.copy(text = clean)
}

private fun ComicBlock.containsReading(other: ComicBlock): Boolean {
    val w = minOf(right, other.right) - maxOf(left, other.left)
    val h = minOf(bottom, other.bottom) - maxOf(top, other.top)
    return w > 0 && h > 0 && w * h >= .75f * minOf(width * height, other.width * other.height) &&
        text.contains(other.text, ignoreCase = true)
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
    if (maxOf(sizeA, sizeB) > size * 1.8f || a.dark != b.dark) return false
    val gap = when (this) {
        Join.COLUMNS -> a.left - b.right
        Join.ACROSS_ROW -> b.left - a.right
        else -> b.top - a.bottom
    }
    if (gap < -size * .25f || gap > size * .8f) return false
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
