package com.charles.livecaptionn.comic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComicImageOutputTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver

    @Test fun longImageKeepsSourceWidthAndDrawsASeamCrossingBalloonOnce() = kotlinx.coroutines.runBlocking {
        val id = UUID.randomUUID().toString()
        val strips = comicStrips(320, 9000)
        val source = publishComicPng(context, id, 1) { stream ->
            writeComicPng(stream, 320, 9000) { put ->
                val row = IntArray(320) { Color.MAGENTA }
                repeat(9000) { y ->
                    row[0] = Color.BLACK or y
                    put(row)
                }
            }
        }
        try {
            val uri = ComicPageImage.open(resolver, source).use { image ->
                var count = 0
                val blocks = image.read { bitmap ->
                    val strip = strips[count++]
                    assertEquals(320, bitmap.width)
                    assertEquals(strip.bottom - strip.top, bitmap.height)
                    if (strip.top <= 1990 && strip.bottom >= 2106) {
                        listOf(ComicBlock("경계", 40, 1990 - strip.top, 280, 2106 - strip.top))
                    } else emptyList()
                }
                assertEquals(strips.size, count)
                assertEquals(1990, blocks.single().top)
                assertFalse(image.hasUnresolvedSeams)
                var calls = 0
                val tall = image.read { bitmap ->
                    calls++
                    val top = bitmap.getPixel(0, 0) and 0xffff
                    val bottom = top + bitmap.height
                    if (top >= 2350 || bottom <= 1800) emptyList()
                    else listOf(ComicBlock(if (top <= 1800 && bottom >= 2350) "긴 대사" else "일부",
                        40, maxOf(1800, top) - top, 280, minOf(2350, bottom) - top))
                }
                assertEquals(strips.size + 1, calls)
                assertEquals("긴 대사", tall.single().text)
                assertEquals(1800, tall.single().top)
                assertEquals(2350, tall.single().bottom)
                assertFalse(image.hasUnresolvedSeams)
                image.save(context, blocks, id, 2)
            }
            try {
                val page = checkNotNull(resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) })
                try {
                    assertEquals(320, page.width)
                    assertEquals(9000, page.height)
                    assertEquals(Color.MAGENTA, page.getPixel(10, 8999))
                    assertEquals(Color.WHITE, page.getPixel(80, 2047))
                    assertEquals(Color.WHITE, page.getPixel(80, 2048))
                    assertTrue((2030..2065).any { y -> (115..205).any { x -> Color.red(page.getPixel(x, y)) < 64 } })
                } finally { page.recycle() }
            } finally { resolver.delete(uri, null, null) }
        } finally { resolver.delete(source, null, null) }
    }

    @Test fun warmPaperKeepsItsColourAndLongDialogueRetainsEveryLine() {
        val page = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        try {
            val paper = Color.rgb(251, 241, 222)
            page.eraseColor(paper)
            val short = ComicBlock("안녕", 40, 80, 360, 160)
            assertEquals(200, ComicImageLayout(400, 200, listOf(short)).outputHeight)
            drawComicImage(page, page.withComicBackgrounds(listOf(short)))
            assertEquals(paper, page.getPixel(80, 120))
            val dense = List(10) { short.copy(text = "내용이 길어도 끝까지 읽을 수 있어요. ".repeat(8)) }
            val layout = ComicImageLayout(400, 200, dense)
            assertTrue(layout.outputHeight > 200)
            val footer = Bitmap.createBitmap(400, layout.outputHeight - 200, Bitmap.Config.ARGB_8888)
            try {
                layout.draw(footer, 200)
                fun hasInk(rows: IntRange) = rows.any { y ->
                    (0 until footer.width step 2).any { x -> Color.red(footer.getPixel(x, y)) < 100 }
                }
                assertTrue(hasInk(0 until minOf(60, footer.height)))
                assertTrue(hasInk(maxOf(0, footer.height - 60) until footer.height))
            } finally { footer.recycle() }
        } finally {
            page.recycle()
        }
    }

    @Test fun publishedPngKeepsArtworkAndUsesLightAndDarkBalloonsInImageCoordinates() {
        val page = Bitmap.createBitmap(400, 640, Bitmap.Config.ARGB_8888)
        val id = UUID.randomUUID().toString()
        val uri = try {
            page.eraseColor(Color.MAGENTA)
            saveComicImage(context, page, listOf(
                ComicBlock("안녕", 40, 80, 360, 180),
                ComicBlock("잘 가", 40, 280, 360, 380, dark = true),
            ), id, 2)
        } finally {
            page.recycle()
        }
        try {
            val columns = arrayOf(Media.DISPLAY_NAME, Media.MIME_TYPE, Media.RELATIVE_PATH, Media.IS_PENDING)
            checkNotNull(resolver.query(uri, columns, null, null, null)).use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals("LiveTranscribe_${id}_0002.png", rows.getString(0))
                assertEquals("image/png", rows.getString(1))
                assertEquals("Pictures/LiveTranscribe", rows.getString(2).trimEnd('/'))
                assertEquals(0, rows.getInt(3))
            }
            val saved = decodeComicImage(resolver, uri)
            try {
                assertTrue(saved.isMutable)
                assertEquals(400, saved.width)
                assertEquals(640, saved.height)
                assertEquals(Color.MAGENTA, saved.getPixel(200, 240))
                assertEquals(Color.WHITE, saved.getPixel(80, 130))
                assertTrue(Color.red(saved.getPixel(80, 330)) < 64)
                // The masks alone cannot satisfy these checks. Both need actual glyphs.
                assertTrue((110..150).any { y -> (140..260).any { x -> Color.red(saved.getPixel(x, y)) < 64 } })
                assertTrue((310..350).any { y -> (140..260).any { x -> Color.green(saved.getPixel(x, y)) > 192 } })
            } finally {
                saved.recycle()
            }
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Suppress("DEPRECATION") // Include pending rows on API 29 as well.
    @Test fun failedWriteRemovesOnlyTheNewPendingItem() {
        val id = UUID.randomUUID().toString()
        val images = MediaStore.setIncludePending(Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY))
        fun matchingRows() = checkNotNull(resolver.query(images, arrayOf(Media._ID),
            "${Media.DISPLAY_NAME} LIKE ?", arrayOf("%$id%"), null)).use { it.count }
        val saved = saveTestPage(id)
        try {
            try {
                publishComicPng(context, id, 2) { stream ->
                    stream.write(1)
                    assertEquals(2, matchingRows())
                    throw IOException("Simulated write failure")
                }
                fail("The partial page must not be published")
            } catch (_: IOException) {
                assertEquals(1, matchingRows())
                assertEquals("image/png", resolver.getType(saved))
            }
        } finally {
            resolver.delete(saved, null, null)
        }
    }

    private fun saveTestPage(id: String) = Bitmap.createBitmap(160, 200, Bitmap.Config.ARGB_8888).let { page ->
        try {
            saveComicImage(context, page, listOf(ComicBlock("가", 10, 10, 80, 80)), id, 1)
        } finally {
            page.recycle()
        }
    }
}
