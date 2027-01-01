package com.charles.livecaptionn.comic

import kotlin.math.abs

/** Half-resolution luminance for a single comparison. Stored in memory only until the delayed read. */
internal class ComicLateInk(
    private val width: Int,
    private val height: Int,
    masks: List<ComicBox>,
    readRow: (Int, IntArray) -> Unit,
) {
    private val cols = (width + 1) / 2
    private val rows = (height + 1) / 2
    private val values = ByteArray(cols * rows) { -1 }

    init {
        val edge = minOf(width, height) / 16
        val upper = IntArray(width)
        val lower = IntArray(width)
        fun light(color: Int) = (color ushr 16 and 255) + 2 * (color ushr 8 and 255) + (color and 255)
        // Average each 2x2 cell so a one-pixel stroke survives on either row or column.
        for (y in edge / 2 until (height - edge + 1) / 2) {
            readRow(maxOf(y * 2, edge), upper)
            readRow(minOf(y * 2 + 1, height - edge - 1), lower)
            for (x in 0 until cols) {
                val left = x * 2
                val right = minOf(left + 1, width - 1)
                val sum = light(upper[left]) + light(upper[right]) + light(lower[left]) + light(lower[right])
                values[y * cols + x] = (sum / 32).toByte()
            }
        }
        // Exclude the entire cell if any pixel belongs to an overlay or control.
        for (mask in masks) {
            val left = maxOf(mask.left, 0)
            val right = minOf(mask.right, width)
            val top = maxOf(mask.top, 0)
            val bottom = minOf(mask.bottom, height)
            if (left >= right || top >= bottom) continue
            for (y in top / 2 until (bottom + 1) / 2) {
                values.fill(-1, y * cols + left / 2, y * cols + (right + 1) / 2)
            }
        }
    }

    /** Group changed pixels across the small gaps between glyphs. A separate badge
     * or control must not turn one line of text into a full-page OCR operation. */
    fun changes(latest: ComicLateInk): List<ComicBox> {
        if (width != latest.width || height != latest.height) return emptyList()
        val affected = IntArray(rows)
        fun differs(i: Int): Boolean {
            val a = values[i].toInt()
            val b = latest.values[i].toInt()
            return a >= 0 && b >= 0 && abs(a - b) > 12
        }
        for (i in values.indices) if (differs(i)) affected[i / cols]++
        val candidates = mutableListOf<ComicBox>()
        val columns = IntArray(cols)
        for (band in spans(affected)) {
            columns.fill(0)
            for (y in band) for (x in columns.indices) if (differs(y * cols + x)) columns[x]++
            for (span in spans(columns)) {
                val count = span.sumOf { columns[it] }
                val w = span.last - span.first + 1
                val h = band.last - band.first + 1
                // Ignore isolated noise, solid blinking indicators and broad changes.
                if (count < 8 || count * 5 > w * h * 4 || w * h > cols * rows / 8) continue
                candidates += ComicBox(span.first * 2, band.first * 2,
                    minOf((span.last + 1) * 2, width), minOf((band.last + 1) * 2, height))
            }
        }
        return candidates.sortedByDescending { it.width * it.height }.take(2)
    }

    private fun spans(counts: IntArray): List<IntRange> {
        val result = mutableListOf<IntRange>()
        var start = -1
        var last = -1
        for (i in counts.indices) {
            if (counts[i] == 0) continue
            if (start >= 0 && i - last > 9) {
                result += start..last
                start = -1
            }
            if (start < 0) start = i
            last = i
        }
        if (start >= 0) result += start..last
        return result
    }
}
