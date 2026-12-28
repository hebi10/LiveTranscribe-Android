package com.charles.livecaptionn.comic

import android.graphics.Bitmap
import android.graphics.Color
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComicImageOutputTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver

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
