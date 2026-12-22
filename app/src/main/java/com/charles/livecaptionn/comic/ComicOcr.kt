package com.charles.livecaptionn.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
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

/** Reuse one bundled recognizer for the selected language across scroll stops. */
internal class ComicOcr(private val source: String) : Closeable {
    private val recognizer = TextRecognition.getClient(
        when (source) {
            "ja" -> JapaneseTextRecognizerOptions.Builder().build()
            "zh" -> ChineseTextRecognizerOptions.Builder().build()
            "en" -> TextRecognizerOptions.DEFAULT_OPTIONS
            else -> throw IllegalArgumentException("지원하지 않는 만화 언어입니다.")
        }
    )

    suspend fun read(bitmap: Bitmap) = readPage(bitmap, detailed = false)
    suspend fun readDetailed(bitmap: Bitmap) = readPage(bitmap, detailed = true)

    private suspend fun readPage(bitmap: Bitmap, detailed: Boolean): List<ComicBlock> = withContext(Dispatchers.Default) {
        val width = bitmap.width
        val height = bitmap.height
        val regular = recognize(bitmap, bitmap, null)
        val blocks = groupComicText(source, width, height, regular)
        if (blocks.isNotEmpty() && !detailed) return@withContext blocks

        // A manual retry also looks for small lettering on partially successful pages.
        // Only one enlarged, overlapping strip is kept in memory at a time.
        val length = maxOf(width, height)
        val count = (length + 959) / 960
        val lines = mutableListOf<ComicBlock>()
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        for (index in 0 until count) {
            ensureActive()
            val start = maxOf(0, length * index / count - 64)
            val end = minOf(length, length * (index + 1) / count + 64)
            val area = if (height >= width) Rect(0, start, width, end) else Rect(start, 0, end, height)
            val zoom = Bitmap.createBitmap(area.width() * 2, area.height() * 2, Bitmap.Config.ARGB_8888)
            try {
                Canvas(zoom).drawBitmap(bitmap, area, Rect(0, 0, zoom.width, zoom.height), paint)
                lines += recognize(zoom, bitmap, area)
            } finally {
                zoom.recycle()
            }
        }
        if (blocks.isEmpty()) groupComicText(source, width, height, lines)
        else groupComicText(source, width, height, regular, lines)
    }

    private suspend fun recognize(input: Bitmap, original: Bitmap, area: Rect?): List<ComicBlock> {
        currentCoroutineContext().ensureActive()
        // InputImage borrows the caller's bitmap. Even on cancellation, wait for
        // ML Kit to finish using its pixels before the caller can recycle it.
        val result = suspendCoroutine<Text> { continuation ->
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
                val bleed = if (source == "en") box.height() / 3 else 0
                ComicBlock(line.text, box.left - bleed, box.top, box.right + bleed,
                    box.bottom, original.isDark(box))
            }.toList()
    }

    override fun close() = recognizer.close()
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
