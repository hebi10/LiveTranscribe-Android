package com.charles.livecaptionn.comic

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Output rows [start,end) are disjoint. OCR reads the shared margins [top,bottom). */
internal data class ComicStrip(val start: Int, val end: Int, val top: Int, val bottom: Int)

internal fun comicStrips(width: Int, height: Int): List<ComicStrip> {
    if (width !in 8..1920 || height !in 1..65535 || height <= 2 * width ||
        width.toLong() * height > 48_000_000L || comicDecodeSize(width, height) == (width to height)) {
        return emptyList()
    }
    val rows = minOf(2048, 4_800_000 / width - 384)
    return (0 until height step rows).map { start ->
        val end = minOf(height, start + rows)
        ComicStrip(start, end, maxOf(0, start - 192), minOf(height, end + 192))
    }
}

internal data class ComicStripReadings(val blocks: List<ComicBlock>, val incomplete: Boolean)

internal suspend fun readComicStrips(
    strips: List<ComicStrip>, recognize: suspend (Int, Int) -> List<ComicBlock>,
): ComicStripReadings {
    val height = strips.last().end
    var page = emptyList<ComicBlock>()
    val clipped = mutableMapOf<Int, MutableList<ComicBlock>>()
    suspend fun read(top: Int, bottom: Int, strip: ComicStrip? = null): List<ComicBlock> {
        currentCoroutineContext().ensureActive()
        return recognize(top, bottom).mapNotNull { block ->
            val mapped = block.copy(top = block.top + top, bottom = block.bottom + top)
            val cutTop = top > 0 && mapped.top < top + 3
            val cutBottom = bottom < height && mapped.bottom >= bottom - 2
            if (strip != null) {
                if (cutTop) clipped.getOrPut(strip.start) { mutableListOf() }.add(mapped)
                if (cutBottom) clipped.getOrPut(strip.end) { mutableListOf() }.add(mapped)
            }
            mapped.takeUnless { cutTop || cutBottom }
        }
    }
    for (strip in strips) {
        page = mergeComicReadings(page, read(strip.top, strip.bottom, strip), preferComplete = true)
    }
    // Only retry if the adjacent strip did not already contain the entire balloon.
    // One bounded band per seam, even when several columns straddle it.
    fun covered(fragment: ComicBlock) = page.any {
        it.top <= fragment.top + 3 && it.bottom >= fragment.bottom - 3 && it.overlapsReading(fragment)
    }
    val limit = strips.maxOf { it.bottom - it.top }
    for ((seam, fragments) in clipped) {
        val missing = fragments.filterNot(::covered)
        if (missing.isEmpty()) continue
        val center = (minOf(seam, missing.minOf { it.top }) + maxOf(seam, missing.maxOf { it.bottom })) / 2
        val top = (center - limit / 2).coerceIn(0, height - limit)
        val recovered = read(top, top + limit).filter { block -> missing.any(block::overlapsReading) }
        page = mergeComicReadings(page, recovered, preferComplete = true)
    }
    return ComicStripReadings(page, clipped.values.any { fragments -> fragments.any { !covered(it) } })
}

/** One continuous zlib stream. Retain one row and one compressed chunk, never the whole scroll. */
internal fun writeComicPng(
    output: OutputStream, width: Int, height: Int, draw: ((IntArray) -> Unit) -> Unit,
) {
    require(width in 1..8192 && height > 0)
    val stream = DataOutputStream(output)
    fun chunk(name: String, data: ByteArray, length: Int = data.size) {
        val type = name.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply { update(type); update(data, 0, length) }
        stream.writeInt(length)
        stream.write(type)
        stream.write(data, 0, length)
        stream.writeInt(crc.value.toInt())
    }
    stream.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
    val header = ByteArrayOutputStream()
    DataOutputStream(header).apply {
        writeInt(width)
        writeInt(height)
        write(byteArrayOf(8, 6, 0, 0, 0))
    }
    chunk("IHDR", header.toByteArray())
    val chunks = object : OutputStream() {
        override fun write(b: Int) = chunk("IDAT", byteArrayOf(b.toByte()))
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len > 0) chunk("IDAT", if (off == 0) b else b.copyOfRange(off, off + len), len)
        }
    }
    val deflater = Deflater(Deflater.BEST_SPEED)
    try {
        val zip = DeflaterOutputStream(chunks, deflater, 32768)
        val row = ByteArray(width * 4 + 1) // no filter, straight RGBA
        var count = 0
        draw { pixels ->
            check(pixels.size == width && count < height)
            var i = 1
            for (pixel in pixels) {
                row[i++] = (pixel ushr 16).toByte()
                row[i++] = (pixel ushr 8).toByte()
                row[i++] = pixel.toByte()
                row[i++] = (pixel ushr 24).toByte()
            }
            zip.write(row)
            count++
        }
        check(count == height)
        zip.finish()
        chunk("IEND", byteArrayOf())
    } finally {
        deflater.end()
    }
}
