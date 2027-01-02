package com.charles.livecaptionn.comic

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Point
import android.graphics.Shader
import kotlin.math.roundToInt

internal val ComicBlock.bounds get() = ComicBox(left, top, right, bottom)

internal data class ComicPaper(
    val shader: BitmapShader, val balloon: ComicBox?, val ink: ColorMatrixColorFilter,
)

/** Find the connected paper surrounding the lettering. Reject open borders,
 * tiny counters inside a character, and components shared by two readings. */
private class Balloon(val crop: ComicBox, val paper: BooleanArray) {
    val left = IntArray(crop.height) { crop.width }
    val right = IntArray(crop.height)
    var top = crop.height
    var bottom = 0
    // A transparent pixel around the component prevents edge clamping on scaled captures.
    val bounds get() = ComicBox(crop.left + left.min() - 1, crop.top + top - 1,
        crop.left + right.max() + 1, crop.top + bottom + 1)
}

private fun Bitmap.closedBalloon(
    crop: ComicBox, block: ComicBlock, blocks: List<ComicBlock>,
): Balloon? {
    val w = crop.width
    val h = crop.height
    val pixels = IntArray(w * h)
    getPixels(pixels, 0, w, crop.left, crop.top, w, h)
    val open = BooleanArray(pixels.size) { i ->
        val color = pixels[i]
        val light = Color.red(color) + 2 * Color.green(color) + Color.blue(color)
        if (block.dark) light < 4 * 88 else light > 4 * 173
    }
    val queue = IntArray(pixels.size)
    val mid = (block.top + block.bottom) / 2 - crop.top
    if (mid !in 0 until h) return null
    // Start beside or between strokes. A hole in a glyph is too small to qualify.
    for (step in intArrayOf(4, 0, 8, 2, 6, 1, 7, 3, 5, -1, 9)) {
        val start = block.left + step * block.bounds.width / 8 - crop.left
        if (start !in 0 until w || !open[mid * w + start]) continue
        val shape = Balloon(crop, open)
        var next = 0
        var n = 0
        fun add(i: Int) {
            if (open[i]) {
                open[i] = false
                queue[n++] = i
            }
        }
        add(mid * w + start)
        while (next < n) {
            val i = queue[next++]
            val x = i % w
            val y = i / w
            if (x == 0 || y == 0 || x == w - 1 || y == h - 1) return null
            shape.left[y] = minOf(x, shape.left[y])
            shape.right[y] = maxOf(x + 1, shape.right[y])
            shape.top = minOf(y, shape.top)
            shape.bottom = maxOf(y + 1, shape.bottom)
            add(i - 1)
            add(i + 1)
            add(i - w)
            add(i + w)
        }
        val bounds = shape.bounds
        if (n < block.bounds.width * block.bounds.height / 2 ||
            bounds.width < block.bounds.width * .85f || bounds.height < block.bounds.height * .85f ||
            (block.left + block.right) / 2 !in bounds.left until bounds.right) continue
        if (n < bounds.width * bounds.height / 3 || blocks.any { other ->
            val y = (other.top + other.bottom) / 2 - crop.top
            val x = (other.left + other.right) / 2 - crop.left
            other !== block && y in 0 until h && x in shape.left[y] until shape.right[y]
        }) return null
        // A tail may leave a notch between two runs of paper in the same row.
        // Reuse the search buffer to retain the exact connected component.
        open.fill(false)
        for (i in 0 until n) open[queue[i]] = true
        return shape
    }
    return null
}

/**
 * A touch-through window has a system opacity limit even on a fully opaque pixel.
 * For a source channel S and window alpha a, the displayed paper is a*P + (1-a)*S.
 * Cancel the source term using P = (target - (1-a)*S)/a, choosing the lightest
 * or darkest target that can hide both black and white. Never keep the whole frame.
 */
internal fun Bitmap.comicPaper(
    blocks: List<ComicBlock>, screen: Point, alpha: Float, padding: Int,
): Map<ComicBox, ComicPaper> {
    if (blocks.isEmpty() || alpha >= 1f || alpha <= .5f) return emptyMap()
    val residual = (1f - alpha) / alpha
    val light = IntArray(256) { (255 - it * residual).roundToInt() }
    val dark = IntArray(256) { ((255 - it) * residual).roundToInt() }
    // Shifting every channel by the difference between the paper targets
    // gives uniform lettering too, with no second copy of the captured pixels.
    fun inkFilter(shift: Float) = ColorMatrixColorFilter(floatArrayOf(
        1f, 0f, 0f, 0f, shift,
        0f, 1f, 0f, 0f, shift,
        0f, 0f, 1f, 0f, shift,
        0f, 0f, 0f, 0f, 255f
    ))
    val offset = 255 * (1 - residual)
    val whiteInk = inkFilter(offset)
    val blackInk = inkFilter(-offset)
    val result = mutableMapOf<ComicBox, ComicPaper>()
    // Cap the per-page working set even on pathological, overlapping OCR results.
    var budget = 1_572_864
    var search = 3_145_728
    for (block in blocks) {
        if (block.background == null || block.bounds in result) continue
        val target = block.bounds.project(width, height, screen.x, screen.y) ?: continue
        val label = target.padded(padding, screen.x, screen.y)
            .project(screen.x, screen.y, width, height) ?: continue
        val margin = (maxOf(label.width, label.height) * 4 / 5).coerceIn(90, 274)
        val area = label.padded(margin, width, height)
        val shape = if (area.width * area.height <= minOf(880_000, search)) {
            search -= area.width * area.height
            closedBalloon(area, block, blocks)?.takeIf { it.bounds.width * it.bounds.height <= budget }
        } else null
        val crop = shape?.bounds ?: label
        val ink = label.padded(maxOf(4, padding / 2), width, height)
        val count = crop.width * crop.height
        if (count > budget) continue
        budget -= count
        val pixels = IntArray(count)
        getPixels(pixels, 0, crop.width, crop.left, crop.top, crop.width, crop.height)
        val inside = if (shape == null) paperInterior(pixels, crop.width, crop.height, block.dark)
            else ComicBox(0, 0, crop.width, crop.height)
        val ramp = minOf(padding * width.toFloat() / screen.x, inside.width / 4f, inside.height / 4f)
            .coerceAtLeast(1f)
        val channel = if (block.dark) dark else light
        for (y in 0 until crop.height) {
            val dy = minOf(y - inside.top, inside.bottom - 1 - y)
            val row = crop.top + y - area.top
            val left = if (shape == null) inside.left else area.left + shape.left[row] - crop.left
            val right = if (shape == null) inside.right else area.left + shape.right[row] - crop.left
            for (x in 0 until crop.width) {
                val i = y * crop.width + x
                val value = pixels[i]
                val distance = minOf(dy, x - left, right - 1 - x)
                // Feather only the padded perimeter. A clear outer row also prevents
                // the shader from stretching an edge stroke past the source rectangle.
                val opacity = if (shape != null) {
                    val inText = x + crop.left in ink.left until ink.right &&
                        y + crop.top in ink.top until ink.bottom
                    if (distance >= 0 && (inText ||
                        shape.paper[row * area.width + crop.left - area.left + x])) 1f else 0f
                } else (distance / ramp).coerceIn(0f, 1f)
                pixels[i] = Color.argb((255 * opacity).roundToInt(), channel[Color.red(value)],
                    channel[Color.green(value)], channel[Color.blue(value)])
            }
        }
        val paper = Bitmap.createBitmap(pixels, crop.width, crop.height, Bitmap.Config.ARGB_8888)
        val shader = BitmapShader(paper, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            // Use the original capture transform, not the relocated Korean label's bounds.
            setLocalMatrix(Matrix().apply {
                setScale(screen.x.toFloat() / width, screen.y.toFloat() / height)
                preTranslate(crop.left.toFloat(), crop.top.toFloat())
            })
        }
        result[block.bounds] = ComicPaper(shader, shape?.bounds?.project(width, height, screen.x, screen.y),
            if (block.dark) whiteInk else blackInk)
    }
    return result
}

/** A balloon outline may cross the entire padded OCR rectangle. Keep the first
 * clear gutter after such an edge, without trimming punctuation isolated in it. */
private fun paperInterior(pixels: IntArray, width: Int, height: Int, dark: Boolean): ComicBox {
    fun inset(depth: Int, length: Int, start: Int, step: Int, stride: Int): Int {
        val covered = BooleanArray(length)
        var count = 0
        for (offset in 0 until depth / 5) {
            var clear = true
            var i = start + offset * step
            for (pos in 0 until length) {
                val color = pixels[i]
                val luma = Color.red(color) + 2 * Color.green(color) + Color.blue(color)
                if (if (dark) luma > 4 * 128 else luma < 4 * 128) {
                    clear = false
                    if (!covered[pos]) {
                        covered[pos] = true
                        count++
                    }
                }
                i += stride
            }
            if (clear && count == length) return offset
        }
        return 0
    }
    return ComicBox(
        inset(width, height, 0, 1, width),
        inset(height, width, 0, width, 1),
        width - inset(width, height, width - 1, -1, width),
        height - inset(height, width, pixels.size - width, -width, 1)
    )
}
