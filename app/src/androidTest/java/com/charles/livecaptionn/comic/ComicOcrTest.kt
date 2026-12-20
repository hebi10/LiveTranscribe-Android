package com.charles.livecaptionn.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComicOcrTest {
    @Test fun readsEnglishInCaptureCoordinatesWithLightAndDarkBackgrounds() = runBlocking {
        val bitmap = Bitmap.createBitmap(840, 600, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 62f }
            canvas.drawColor(Color.WHITE)
            canvas.drawText("Hello world", 105f, 170f, paint)
            canvas.drawRect(0f, 300f, 840f, 600f, paint)
            paint.color = Color.WHITE
            canvas.drawText("Good morning", 200f, 475f, paint)

            val blocks = ComicOcr("en").use { it.read(bitmap) }
            val light = blocks.first { it.text.contains("Hello", ignoreCase = true) }
            val dark = blocks.first { it.text.contains("morning", ignoreCase = true) }
            assertTrue("light bounds $light", light.left in 80..130 && light.top in 90..145 && light.bottom in 155..200)
            assertTrue("dark bounds $dark", dark.left in 170..230 && dark.top in 395..450 && dark.bottom in 460..505)
            assertEquals(false, light.dark)
            assertEquals(true, dark.dark)
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun readsJapaneseAndChineseUsingTheSelectedModel() = runBlocking {
        val bitmap = Bitmap.createBitmap(840, 480, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 60f }
            for ((language, text) in listOf("ja" to "こんにちは世界", "zh" to "今天天气很好")) {
                canvas.drawColor(Color.WHITE)
                paint.textLocale = Locale.forLanguageTag(language)
                canvas.drawText(text, 150f, 250f, paint)
                val blocks = ComicOcr(language).use { it.read(bitmap) }
                assertTrue(language, blocks.any { it.text.contains(text.take(3)) })
            }
        } finally {
            bitmap.recycle()
        }
    }
}
