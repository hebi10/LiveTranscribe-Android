package com.charles.livecaptionn.comic

import android.graphics.Bitmap
import android.graphics.Color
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val MAX_OCR_LINES = 192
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

    suspend fun read(bitmap: Bitmap): List<ComicBlock> = withContext(Dispatchers.Default) {
        ensureActive()
        // InputImage borrows the caller's bitmap. Even on cancellation, wait for
        // ML Kit to finish using its pixels before the caller can recycle it.
        val result = suspendCoroutine<Text> { continuation ->
            recognizer.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener(direct) { task ->
                if (task.isSuccessful) continuation.resume(task.result)
                else continuation.resumeWithException(task.exception ?: CancellationException("OCR cancelled"))
            }
        }
        ensureActive()
        val lines = result.textBlocks.asSequence().flatMap { it.lines.asSequence() }
            .take(MAX_OCR_LINES)
            .mapNotNull { line ->
                val box = line.boundingBox ?: return@mapNotNull null
                // Latin OCR can report the inset of the first glyph rather than its left edge.
                // Include its side bearings in the backdrop without joining the adjacent bubble.
                val bleed = if (source == "en") box.height() / 3 else 0
                ComicBlock(line.text, box.left - bleed, box.top, box.right + bleed,
                    box.bottom, bitmap.isDark(box))
            }.toList()
        groupComicText(source, bitmap.width, bitmap.height, lines)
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
