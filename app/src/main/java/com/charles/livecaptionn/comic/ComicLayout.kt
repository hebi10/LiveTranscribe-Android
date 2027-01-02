package com.charles.livecaptionn.comic

import kotlin.math.ceil
import kotlin.math.sqrt

/** Avoid resampling glyph edges when a tall phone fits the existing capture pixel budget. */
internal fun comicCaptureScale(width: Int, height: Int): Float {
    val short = minOf(width, height)
    if (short <= 1200 && width.toLong() * height <= 1200L * 2240) return 1f
    return minOf(2240f / maxOf(width, height), 1200f / short)
}

/** Pixel bounds with exclusive right and bottom edges, in either capture or display coordinates. */
internal data class ComicBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top

    /** Round outwards in both directions so the capture mask also includes the antialiased edges. */
    fun project(fromWidth: Int, fromHeight: Int, toWidth: Int, toHeight: Int): ComicBox? {
        if (minOf(fromWidth, fromHeight, toWidth, toHeight) <= 0) return null
        val l = left.coerceAtLeast(0)
        val t = top.coerceAtLeast(0)
        val r = right.coerceAtMost(fromWidth)
        val b = bottom.coerceAtMost(fromHeight)
        if (r <= l || b <= t) return null
        return ComicBox(
            (l.toLong() * toWidth / fromWidth).toInt(),
            (t.toLong() * toHeight / fromHeight).toInt(),
            ((r.toLong() * toWidth + fromWidth - 1) / fromWidth).toInt(),
            ((b.toLong() * toHeight + fromHeight - 1) / fromHeight).toInt()
        )
    }

    fun textWidth(characters: Int, em: Float, available: Int): Int {
        // Reserve a few horizontal syllables even if OCR saw a single vertical column.
        val columns = ceil(sqrt(characters * 1.6f)).toInt().coerceIn(minOf(4, characters), 14)
        return maxOf(width, ceil(columns * em).toInt()).coerceAtMost(available)
    }

    fun padded(padding: Int, screenWidth: Int, screenHeight: Int) = ComicBox(
        maxOf(0, left - padding), maxOf(0, top - padding),
        minOf(screenWidth, right + padding), minOf(screenHeight, bottom + padding)
    )

    fun centered(wantedWidth: Int, wantedHeight: Int, bounds: ComicBox): ComicBox {
        val w = minOf(wantedWidth, bounds.width)
        val h = minOf(wantedHeight, bounds.height)
        val x = ((left + right - w) / 2).coerceIn(bounds.left, bounds.right - w)
        val y = ((top + bottom - h) / 2).coerceIn(bounds.top, bounds.bottom - h)
        return ComicBox(x, y, x + w, y + h)
    }

    /** Place only the padded translation. The original has its own fixed backdrop. */
    fun place(
        wantedWidth: Int, wantedHeight: Int, screenWidth: Int, screenHeight: Int, occupied: List<ComicBox>
    ): ComicBox? {
        val ideal = centered(wantedWidth, wantedHeight, ComicBox(0, 0, screenWidth, screenHeight))
        if (occupied.none(ideal::intersects)) return ideal

        // A closest free position is centered or flush with a neighbor on each axis.
        // Combine both axes: a gap in a corner can be bounded by two different labels.
        val xs = mutableSetOf(ideal.left)
        val ys = mutableSetOf(ideal.top)
        for (other in occupied) {
            xs += other.right
            xs += other.left - ideal.width
            ys += other.bottom
            ys += other.top - ideal.height
        }
        var nearest: ComicBox? = null
        var bestDistance = Long.MAX_VALUE
        for (x in xs) {
            if (x < 0 || x + ideal.width > screenWidth) continue
            for (y in ys) {
                if (y < 0 || y + ideal.height > screenHeight) continue
                val dx = (x - ideal.left).toLong()
                val dy = (y - ideal.top).toLong()
                val distance = dx * dx + dy * dy
                if (distance >= bestDistance) continue
                val candidate = ComicBox(x, y, x + ideal.width, y + ideal.height)
                if (occupied.any(candidate::intersects)) continue
                nearest = candidate
                bestDistance = distance
            }
        }
        return nearest
    }

    private fun intersects(other: ComicBox) =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun captureMasks(label: ComicBox): List<ComicBox> {
        if (!intersects(label)) return listOf(this, label)
        return listOf(ComicBox(minOf(left, label.left), minOf(top, label.top),
            maxOf(right, label.right), maxOf(bottom, label.bottom)))
    }
}

/** Only for pages where a measured translation cannot fit anywhere without a collision. */
internal fun comicReadingSlots(count: Int, width: Int, height: Int, minRowHeight: Int): List<ComicBox> {
    val maxRows = (height / minRowHeight).coerceAtLeast(1)
    val columns = (count + maxRows - 1) / maxRows
    val rows = (count + columns - 1) / columns
    return List(count) { i ->
        val row = i / columns
        val column = i % columns
        ComicBox(column * width / columns, row * height / rows,
            (column + 1) * width / columns, (row + 1) * height / rows)
    }
}

/** Prefer Korean word breaks inside a tall balloon when they fit the available height. */
internal fun comicWrap(text: String, fits: (String) -> Boolean): String =
    text.lineSequence().joinToString("\n") { paragraph ->
        val rows = mutableListOf<String>()
        var row = ""
        for (word in paragraph.split(' ').filter { it.isNotEmpty() }) {
            val combined = if (row.isEmpty()) word else "$row $word"
            if (row.isNotEmpty() && !fits(combined)) {
                rows += row
                row = word
            } else row = combined
        }
        rows += row
        rows.joinToString("\n")
    }
