package com.charles.livecaptionn.comic

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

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

    fun place(
        wantedWidth: Int, wantedHeight: Int, screenWidth: Int, screenHeight: Int, occupied: List<ComicBox>
    ): ComicBox {
        val w = wantedWidth.coerceIn(width, screenWidth)
        val h = wantedHeight.coerceIn(height, screenHeight)
        fun fit(x: Int, y: Int): ComicBox {
            // Keep the entire original text inside the backdrop even in crowded panels.
            val l = x.coerceIn(maxOf(0, right - w), minOf(left, screenWidth - w))
            val t = y.coerceIn(maxOf(0, bottom - h), minOf(top, screenHeight - h))
            return ComicBox(l, t, l + w, t + h)
        }
        val centered = fit((left + right - w) / 2, (top + bottom - h) / 2)
        val conflicts = occupied.filter { centered.overlap(it) > 0 }
        if (conflicts.isEmpty()) return centered

        // Prefer the nearest clear side.
        val candidates = mutableListOf(centered)
        for (other in conflicts) {
            candidates += fit(other.left - w, centered.top)
            candidates += fit(other.right, centered.top)
            candidates += fit(centered.left, other.top - h)
            candidates += fit(centered.left, other.bottom)
        }
        return candidates.minWith(
            compareBy<ComicBox> { candidate -> occupied.sumOf { candidate.overlap(it) } }
                .thenBy { abs(it.left - centered.left) + abs(it.top - centered.top) }
        )
    }

    private fun overlap(other: ComicBox): Int =
        (minOf(right, other.right) - maxOf(left, other.left)).coerceAtLeast(0) *
            (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0)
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
