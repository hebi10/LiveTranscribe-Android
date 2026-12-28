package com.charles.livecaptionn.comic

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A page is owned by a single job. The input document is only ever opened for reading. */
internal class ComicPageImage private constructor(
    private val single: Bitmap?,
    private val decoder: BitmapRegionDecoder?,
    private val strips: List<ComicStrip>,
) : Closeable {
    companion object {
        fun open(resolver: ContentResolver, uri: Uri): ComicPageImage {
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, info) }
            val strips = comicStrips(info.outWidth, info.outHeight)
            // RegionDecoder uses raw pixel coordinates. Keep ImageDecoder's EXIF handling
            // for rotated sources and formats without reliable region decoding.
            if (strips.isNotEmpty() && info.outMimeType in setOf("image/png", "image/jpeg", "image/webp")) {
                val region = try {
                    val orientation = resolver.openInputStream(uri)?.use {
                        ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
                    }
                    if (orientation == ExifInterface.ORIENTATION_NORMAL ||
                        orientation == ExifInterface.ORIENTATION_UNDEFINED) resolver.openInputStream(uri)?.use {
                        @Suppress("DEPRECATION")
                        BitmapRegionDecoder.newInstance(it, false)
                    } else null
                } catch (_: IOException) { null }
                if (region != null) return ComicPageImage(null, region, strips)
            }
            return ComicPageImage(decodeComicImage(resolver, uri), null, emptyList())
        }
    }

    private fun band(top: Int, bottom: Int): Bitmap {
        val source = checkNotNull(decoder)
        return source.decodeRegion(Rect(0, top, source.width, bottom), BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }) ?: throw IOException("Cannot read page region")
    }

    suspend fun read(readText: suspend (Bitmap) -> List<ComicBlock>): List<ComicBlock> {
        suspend fun recognize(bitmap: Bitmap) = bitmap.withComicBackgrounds(readText(bitmap))
        single?.let { return recognize(it) }
        val height = checkNotNull(decoder).height
        var page = emptyList<ComicBlock>()
        for (strip in strips) {
            currentCoroutineContext().ensureActive()
            val bitmap = band(strip.top, strip.bottom)
            try {
                val blocks = recognize(bitmap).mapNotNull { block ->
                    if ((strip.top > 0 && block.top < 3) ||
                        (strip.bottom < height && block.bottom >= bitmap.height - 2)) null
                    else block.copy(top = block.top + strip.top, bottom = block.bottom + strip.top)
                }
                page = mergeComicReadings(page, blocks, preferComplete = true)
            } finally {
                bitmap.recycle()
            }
        }
        return page
    }

    suspend fun save(context: Context, translated: List<ComicBlock>, id: String, page: Int): Uri {
        val job = currentCoroutineContext()
        val layout = ComicImageLayout(single?.width ?: checkNotNull(decoder).width,
            single?.height ?: checkNotNull(decoder).height, translated)
        job.ensureActive()
        return publishComicPng(context, id, page) { stream ->
            if (single != null && layout.height == layout.outputHeight) {
                layout.draw(single, 0)
                job.ensureActive()
                if (!single.compress(Bitmap.CompressFormat.PNG, 100, stream)) throw IOException("PNG encoding failed")
            } else {
                writeComicPng(stream, layout.width, layout.outputHeight) { put ->
                    val pixels = IntArray(layout.width)
                    fun emit(image: Bitmap, top: Int) {
                        job.ensureActive()
                        layout.draw(image, top)
                        for (y in 0 until image.height) {
                            if (y % 32 == 0) job.ensureActive()
                            image.getPixels(pixels, 0, layout.width, 0, y, layout.width, 1)
                            put(pixels)
                        }
                    }
                    if (single != null) emit(single, 0)
                    for (strip in strips) {
                        job.ensureActive()
                        val tile = band(strip.start, strip.end)
                        try {
                            if (tile.isMutable) emit(tile, strip.start) else {
                                val copy = tile.copy(Bitmap.Config.ARGB_8888, true) ?: throw IOException()
                                try { emit(copy, strip.start) } finally { copy.recycle() }
                            }
                        } finally { tile.recycle() }
                    }
                    for (top in layout.height until layout.outputHeight step 256) {
                        val footer = Bitmap.createBitmap(layout.width, minOf(256, layout.outputHeight - top),
                            Bitmap.Config.ARGB_8888)
                        try { emit(footer, top) } finally { footer.recycle() }
                    }
                }
            }
            job.ensureActive()
        }
    }

    override fun close() {
        single?.recycle()
        decoder?.recycle()
    }
}

internal fun decodeComicImage(resolver: ContentResolver, uri: Uri): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        val (width, height) = comicDecodeSize(info.size.width, info.size.height)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.isMutableRequired = true
        decoder.setTargetSize(width, height)
    }
