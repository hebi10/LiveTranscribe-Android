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
    @Test fun faintAndInvertedSmallPrintCanTriggerLocalRecovery() = runBlocking {
        val page = Bitmap.createBitmap(720, 960, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(page)
            val pen = Paint()
            canvas.drawColor(Color.rgb(230, 230, 230))
            pen.color = Color.rgb(28, 28, 28)
            canvas.drawRect(0f, 480f, 720f, 960f, pen)
            // Repeated hairlines simulate missed lettering on quiet paper.
            for ((top, shade) in listOf(194f to 184, 734f to 74)) {
                pen.color = Color.rgb(shade, shade, shade)
                repeat(14) { i ->
                    val left = 320f + i * 4
                    canvas.drawRect(left, top, left + 2, top + 11, pen)
                }
            }
            val windows = page.smallAreas(emptyList(), emptyList())
            assertEquals(2, windows.size)
            assertTrue(windows.first().bounds.contains(350, 200))
            assertTrue(windows.last().bounds.contains(350, 740))
            val known = ComicBlock("Hello!", 310, 188, 385, 211)
            assertEquals(1, page.smallAreas(emptyList(), listOf(known)).size)
            page.eraseColor(Color.rgb(210, 210, 210))
            assertTrue(page.smallAreas(emptyList(), emptyList()).isEmpty())
        } finally { page.recycle() }
    }

    @Test fun tinyDimSpeechRemainsReadableOnBothDarkAndLightPaper() = runBlocking {
        val page = Bitmap.createBitmap(720, 960, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(page)
            val pen = Paint(Paint.ANTI_ALIAS_FLAG)
            canvas.drawColor(Color.rgb(230, 230, 230))
            pen.color = Color.rgb(28, 28, 28)
            canvas.drawRect(0f, 480f, 720f, 960f, pen)
            pen.textSize = 44f
            pen.color = Color.BLACK
            canvas.drawText("Wait for me!", 120f, 146f, pen)
            pen.textSize = 12f
            pen.color = Color.rgb(178, 178, 178)
            canvas.drawText("Hello again", 320f, 354f, pen)
            pen.color = Color.rgb(80, 80, 80)
            canvas.drawText("Thank you!", 320f, 756f, pen)
            ComicOcr("en").use { reader ->
                val result = reader.read(page)
                assertTrue(reader.lastRead.recoveryAreas <= 2)
                assertEquals("Readings $result", 3, result.size)
                assertTrue(result[0].text.contains("Wait", true))
                assertTrue(result[1].text.contains("Hello", true) && !result[1].dark && result[1].top in 334..352)
                assertTrue(result[2].text.contains("Thank", true) && result[2].dark && result[2].top in 736..754)
            }
        } finally { page.recycle() }
    }

    @Test fun aHintClippedByTheFirstCropGetsASecondCropWithRoomAroundIt() = runBlocking {
        val page = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        try {
            val first = ComicBlock("Wait!", 490, 1234, 530, 1241)
            val inside = ComicBlock("Hello", 603, 1234, 645, 1241)
            val clipped = ComicBlock("Thanks", 732, 1234, 770, 1241)
            val third = ComicBlock("Stop!", 110, 1550, 144, 1557)
            val areas = page.smallAreas(listOf(first, inside, clipped, third), emptyList())
            assertEquals(listOf(first, clipped), areas.map { it.hint })
            assertTrue(areas.last().bounds.right >= clipped.right + 2)
        } finally { page.recycle() }
    }

    @Test fun twoTinyBalloonsAreRecoveredAlongsideFourLargeOnes() = runBlocking {
        val page = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(page)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 44f }
            canvas.drawColor(Color.WHITE)
            repeat(4) { canvas.drawText("Wait for me!", 160f, 220f + it * 268, paint) }
            paint.textSize = 10f
            canvas.drawText("Hello again", 488f, 1260f, paint)
            canvas.drawText("Thank you!", 204f, 1580f, paint)
            for (source in listOf("en", "auto")) ComicOcr(source).use { reader ->
                val blocks = reader.read(page)
                assertEquals("$source $blocks", 6, blocks.size)
                assertTrue(reader.lastRead.recoveryAreas in 1..2)
                assertTrue(reader.lastRead.acceptedLines >= 6)
                assertEquals(4, blocks.count { it.text.contains("Wait", true) })
                assertTrue(blocks.any { it.text.contains("Hello", true) && it.top in 1238..1258 })
                assertTrue(blocks.any { it.text.contains("Thank", true) && it.top in 1558..1578 })
            }
        } finally { page.recycle() }
    }

    @Test fun detailedAutomaticReadDoesNotDuplicateKanaAtTheSamePosition() = runBlocking {
        val page = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(page)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 52f; textLocale = Locale.JAPAN }
            canvas.drawColor(Color.WHITE)
            canvas.drawText("もう着くよ", 180f, 300f, paint)
            paint.textSize = 28f
            canvas.drawText("またね", 488f, 1260f, paint)
            ComicOcr("auto").use { reader ->
                for (blocks in listOf(reader.read(page), reader.readDetailed(page))) {
                    assertEquals("$blocks", 2, blocks.size)
                    assertEquals("またね", blocks.last().text.filter(Char::isLetter))
                }
            }
        } finally { page.recycle() }
    }

    @Test fun smallReadingAboveKanjiDoesNotBecomeASecondSentence() = runBlocking {
        val page = Bitmap.createBitmap(900, 720, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(page)
            canvas.drawColor(Color.WHITE)
            val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { textLocale = Locale.JAPAN }
            brush.textSize = 34f
            canvas.drawText("とうきょう", 145f, 285f, brush)
            brush.textSize = 96f
            canvas.drawText("東京へ行こう", 134f, 380f, brush)
            ComicOcr("ja", fullPage = true).use { reader ->
                val blocks = reader.read(page)
                val dialogue = blocks.joinToString("") { it.text }.replace(" ", "")
                assertTrue("Kanji and body text remain", dialogue.contains("東京") && dialogue.contains("行こう"))
                assertTrue("Reading is not dialogue", !dialogue.contains("とうきょう"))
            }
        } finally { page.recycle() }
    }

    @Test fun selectedRegionIncludesEdgeDialogueAndReportsCropCoordinates() = runBlocking {
        val crop = Bitmap.createBitmap(840, 640, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(crop)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 58f }
            canvas.drawText("Wait for me!", 100f, 58f, paint)
            canvas.drawText("Menu", 100f, 330f, paint)
            ComicOcr("en").use { reader ->
                val blocks = reader.readRegion(crop)
                assertTrue(blocks.any { it.text.contains("Wait", true) && it.top in 0..39 })
                assertTrue(blocks.none { it.text.equals("Menu", true) })
                assertEquals(blocks.size, reader.lastRead.balloons)
            }
        } finally {
            crop.recycle()
        }
    }

    @Test fun oneFrameContainsJapaneseKanjiEnglishAndAnIsolatedSmallLine() = runBlocking {
        val page = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(page)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 76f; textLocale = Locale.JAPAN }
            canvas.drawText("こんにちは世界", 150f, 310f, paint)
            paint.textLocale = Locale.US
            paint.textSize = 68f
            canvas.drawText("Wait for me!", 140f, 740f, paint)
            paint.textSize = 10f
            canvas.drawText("Hello again", 488f, 1260f, paint)
            ComicOcr("auto").use { reader ->
                val blocks = reader.read(page)
                assertTrue("Japanese dialogue", blocks.any { it.text.contains("こんにちは") && it.text.contains("世界") })
                assertTrue("English dialogue", blocks.any { it.text.contains("Wait", true) })
                assertTrue("Small dialogue", blocks.any { it.text.contains("Hello", true) && it.top in 1238..1258 })
                assertEquals(blocks.size, reader.lastRead.balloons)
            }
        } finally {
            page.recycle()
        }
    }

    @Test fun automaticReaderSwitchesLanguagesWithoutRestartingTheSession() = runBlocking {
        val bitmap = Bitmap.createBitmap(840, 480, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 60f }
            ComicOcr("auto").use { reader ->
                for ((language, text) in listOf("zh" to "今天天气很好", "en" to "Hello world", "ja" to "こんにちは世界")) {
                    canvas.drawColor(Color.WHITE)
                    paint.textLocale = Locale.forLanguageTag(language)
                    canvas.drawText(text, 150f, 250f, paint)
                    val blocks = reader.read(bitmap)
                    assertTrue(language, blocks.any { it.text.contains(text.take(3), ignoreCase = true) })
                    assertEquals(language, detectComicLanguage(blocks))
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun detailedReadKeepsFourLargeBubblesAndFindsTheSmallFifth() = runBlocking {
        val page = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(page)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 44f }
            canvas.drawColor(Color.WHITE)
            repeat(4) { canvas.drawText("Wait for me!", 160f, 220f + it * 268, paint) }
            paint.textSize = 10f
            canvas.drawText("Hello again", 488f, 1260f, paint)
            paint.textSize = 36f
            canvas.drawText("Menu", 150f, 1540f, paint)
            val blocks = ComicOcr("en").use { it.readDetailed(page) }
            assertEquals(5, blocks.size)
            assertEquals(4, blocks.count { it.text.contains("Wait", true) })
            assertTrue(blocks.last().text.contains("Hello", true) && blocks.last().top in 1238..1258)
        } finally {
            page.recycle()
        }
    }

    @Test fun aParagraphTallerThanOneRelayEntryStillHasDialogue() = runBlocking {
        val page = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(page)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 38f }
            canvas.drawColor(Color.WHITE)
            repeat(9) { line ->
                canvas.drawText("Tomorrow we will return to the station.", 100f, 420f + line * 46, paint)
            }
            val blocks = ComicOcr("en").use { it.read(page) }
            assertTrue("The paragraph was discarded", blocks.sumOf { it.text.length } > 240)
            assertTrue(blocks.any { it.top < 420 } && blocks.any { it.bottom > 770 })
        } finally {
            page.recycle()
        }
    }

    @Test fun smallTypeOnAnOtherwiseEmptyFrameReturnsToItsOriginalLocation() = runBlocking {
        val page = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(page)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f }
            canvas.drawColor(Color.WHITE)
            canvas.drawText("Hello again", 488f, 1260f, paint)
            val blocks = ComicOcr("en").use { it.read(page) }
            assertTrue("Missing small dialogue or wrong scale: $blocks", blocks.any {
                it.text.contains("Hello", true) && it.left in 475..495 && it.top in 1238..1258 &&
                    it.right in 525..585 && it.bottom in 1256..1266
            })
        } finally {
            page.recycle()
        }
    }

    @Test fun readsTheLastLineOfADensePage() = runBlocking {
        val page = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(page)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 38f }
            canvas.drawColor(Color.WHITE)
            repeat(16) { line ->
                canvas.drawText("Please come back soon", 118f, 150f + line * 100, paint)
            }
            canvas.drawText("See you tomorrow", 120f, 1770f, paint)
            ComicOcr("en").use { reader ->
                for (blocks in listOf(reader.read(page), reader.readDetailed(page))) {
                    assertEquals(17, blocks.size)
                    assertTrue(blocks.last().text.contains("tomorrow", true) && blocks.last().top > 1700)
                }
            }
        } finally {
            page.recycle()
        }
    }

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
