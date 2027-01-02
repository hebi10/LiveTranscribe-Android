package com.charles.livecaptionn.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Local, synthetic text only. A missed line, a wrong reading and a slow model are different failures. */
@RunWith(AndroidJUnit4::class)
class ComicOcrSamplesTest {
    private enum class Style { SMALL, INVERTED, FAINT, STYLIZED, COLUMN_OR_EDGE }

    @Test fun threeVerticalColumnsUseOneBalloonUntilAnInkDividerSeparatesThem() = runBlocking {
        val page = Bitmap.createBitmap(920, 740, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(page)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textLocale = Locale.JAPANESE
                textSize = 74f
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            listOf("雨だよ！", "急いで！", "走ろう！").forEachIndexed { j, text ->
                text.forEachIndexed { i, c ->
                    canvas.drawText(c.toString(), 609f - j * 149f, 274f + i * 81f, paint)
                }
            }
            ComicOcr("auto").use { reader ->
                fun words(blocks: List<ComicBlock>) = blocks.map { it.text.filter(Char::isLetter) }
                assertEquals(listOf("雨だよ急いで走ろう"), words(reader.read(page)))
                canvas.drawRect(380f, 100f, 387f, 620f, paint)
                val separate = reader.read(page)
                assertEquals(listOf("雨だよ急いで", "走ろう"), words(separate.comicReadingOrder(true)))
                assertEquals(listOf("走ろう", "雨だよ急いで"), words(separate.comicReadingOrder(false)))
            }
        } finally { page.recycle() }
    }

    @Test fun verticalRubyDoesNotDuplicateOrChangeTheUnderlyingKanji() = runBlocking {
        val page = Bitmap.createBitmap(180, 360, Bitmap.Config.ARGB_8888)
        try {
            ComicOcr("auto", fullPage = true).use { reader ->
                draw(page, "ja", "学校へ", 1, Style.COLUMN_OR_EDGE, vertical = true)
                val automatic = reader.read(page)
                assertEquals(listOf("学校へ"), automatic.map { it.text })
                assertTrue(automatic.single().hasFurigana)
                draw(page, "ja", "明日も", 3, Style.COLUMN_OR_EDGE, vertical = true)
                val detailed = reader.readDetailed(page)
                assertEquals(listOf("明日も"), detailed.map { it.text })
                assertTrue(detailed.single().hasFurigana)
            }
        } finally { page.recycle() }
    }

    @Test fun twentySmallPagesPerLanguageReportAutomaticAndManualReadings() = runBlocking {
        val samples = mapOf(
            "ja" to listOf("東京へ", "学校へ", "電車だ", "明日も"),
            "zh" to listOf("没关系", "现在走", "我們走", "你好嗎"),
            "en" to listOf("Hello again", "Wait for me", "Thank you", "See you"),
        )
        val missed = mutableListOf<String>()
        ComicOcr("auto", fullPage = true).use { reader ->
            for ((language, words) in samples) {
                val durations = mutableListOf<Long>()
                var found = 0
                var exact = 0
                var recovered = 0
                var corrected = 0
                var retries = 0
                var retryMs = 0L
                var calls = 0
                for (style in Style.entries) for ((index, word) in words.withIndex()) {
                    val vertical = style == Style.COLUMN_OR_EDGE && language != "en"
                    val page = Bitmap.createBitmap(if (vertical) 180 else 360, if (vertical) 360 else 180,
                        Bitmap.Config.ARGB_8888)
                    try {
                        val ink = draw(page, language, word, index, style, vertical)
                        fun ComicBlock.onInk() = ink.intersects(left, top, right, bottom)
                        fun List<ComicBlock>.correct() = size == 1 && single().onInk() &&
                            single().text.filter(Char::isLetterOrDigit).equals(word.filter(Char::isLetterOrDigit), true)
                        val start = SystemClock.elapsedRealtime()
                        val initial = reader.read(page)
                        durations += SystemClock.elapsedRealtime() - start
                        calls += reader.lastRead.recognizerCalls
                        val located = initial.any { it.onInk() }
                        if (located) found++
                        if (initial.correct()) {
                            exact++
                            continue
                        }
                        retries++
                        val retryStart = SystemClock.elapsedRealtime()
                        val retry = reader.readDetailed(page)
                        retryMs += SystemClock.elapsedRealtime() - retryStart
                        val retryLocated = retry.any { it.onInk() }
                        if (!located && retryLocated) recovered++
                        if (retry.correct()) corrected++
                        Log.i("ComicOcrQA", "$language $style #$index found=$located blocks=${initial.size} " +
                            "retryFound=$retryLocated retryExact=${retry.correct()}")
                    } finally {
                        page.recycle()
                    }
                }
                durations.sort()
                val total = durations.size
                Log.i("ComicOcrQA", "$language $total samples found=$found exact=$exact calls=$calls " +
                    "medianMs=${(durations[9] + durations[10]) / 2} p95Ms=${durations[18]} " +
                    "retries=$retries retryMs=$retryMs foundAfter=${found + recovered} exactAfter=${exact + corrected}")
                if ((found + recovered) * 100 < total * 95) missed += "$language ${found + recovered}/$total"
            }
        }
        assertTrue("Less than 95% of synthetic lines located after one reread: $missed", missed.isEmpty())
    }

    private fun draw(
        page: Bitmap, language: String, text: String, index: Int, style: Style, vertical: Boolean,
    ): Rect {
        val canvas = Canvas(page)
        val dark = style == Style.INVERTED
        canvas.drawColor(if (dark) Color.rgb(22, 22, 22) else Color.WHITE)
        val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textLocale = Locale.forLanguageTag(language)
            color = when {
                dark -> Color.WHITE
                style == Style.FAINT -> Color.rgb(204, 204, 204)
                else -> Color.BLACK
            }
            textSize = when {
                vertical -> 38f
                style == Style.SMALL -> 16f
                else -> 28f
            }
            if (style == Style.STYLIZED) {
                typeface = Typeface.create(if (language == "en") "cursive" else "serif", Typeface.NORMAL)
                textSkewX = -.08f
            }
        }
        if (vertical) {
            text.forEachIndexed { i, c -> canvas.drawText(c.toString(), 62f, 86f + i * 42, brush) }
            if (language == "ja") {
                val ruby = listOf("とうきょう", "がっこう", "でんしゃ", "あした")[index]
                brush.textSize = 13f
                ruby.forEachIndexed { i, c -> canvas.drawText(c.toString(), 104f, 67f + i * 14, brush) }
            }
            return Rect(62, 49, 100, 92 + (text.length - 1) * 42)
        }
        val edge = style == Style.COLUMN_OR_EDGE
        val x = if (edge) 3 else 54
        val y = if (edge) 27 else 100
        canvas.drawText(text, x.toFloat(), y.toFloat(), brush)
        return Rect().apply {
            brush.getTextBounds(text, 0, text.length, this)
            offset(x, y)
        }
    }
}
