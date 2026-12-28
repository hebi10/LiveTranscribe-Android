package com.charles.livecaptionn.comic

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ComicStripTest {
    @Test fun tallBalloonsClippedInBothStripsGetOneSharedRecoveryRead() = runBlocking {
        val strips = comicStrips(1000, 10000)
        val expected = listOf(
            ComicBlock("行かないで", 500, 1800, 570, 2350, hasFurigana = true),
            ComicBlock("待って", 710, 1840, 770, 2440),
            ComicBlock("本当？", 100, 1980, 190, 2100),
        )
        var reads = 0
        val result = readComicStrips(strips) { top, bottom ->
            reads++
            assertTrue(bottom - top <= 2432)
            expected.filter { it.bottom > top && it.top < bottom }.map {
                it.copy(text = if (it.top < top || it.bottom > bottom) "断片" else it.text,
                    top = maxOf(it.top, top) - top, bottom = minOf(it.bottom, bottom) - top)
            }
        }
        assertEquals(expected, result.blocks)
        assertFalse(result.incomplete)
        assertEquals(strips.size + 1, reads)
    }

    @Test fun completeNeighborAndPhysicalPageEdgesDoNotCostAnExtraRead() = runBlocking {
        val strips = comicStrips(1000, 10000)
        var reads = 0
        val result = readComicStrips(strips) { top, bottom ->
            reads++
            when (top) {
                0 -> listOf(ComicBlock("先頭", 80, 0, 160, 100), ComicBlock("探", 40, 2100, 90, bottom))
                1856 -> listOf(ComicBlock("探して", 40, 2100 - top, 90, 2310 - top))
                else -> if (bottom == 10000) listOf(ComicBlock("最後", 80, 9900 - top, 160, 10000 - top))
                    else emptyList()
            }
        }
        assertEquals(listOf("先頭", "探して", "最後"), result.blocks.map { it.text })
        assertFalse(result.incomplete)
        assertEquals(strips.size, reads)
    }

    @Test fun unresolvedSeamCannotSilentlyCountAsACompletePage() = runBlocking {
        val strips = comicStrips(1000, 10000)
        val result = readComicStrips(strips) { top, bottom ->
            if (top == 0) listOf(ComicBlock("無事", 20, 60, 100, 160),
                ComicBlock("途中", 130, 1800, 190, bottom)) else emptyList()
        }
        assertEquals(listOf("無事"), result.blocks.map { it.text })
        assertTrue(result.incomplete)
    }

    @Test fun useBookTermsOnlyOnTranslatedTextWithoutCascading() {
        val book = ComicBookOptions(terms = "히로=히로시\n히로시=히로 군")
        val original = listOf(ComicBlock("히로, 히로시", 5, 8, 55, 88))
        assertEquals("히로시, 히로 군", book.letter(original).single().text)
        assertEquals("히로, 히로시", original.single().text)
        assertFalse(ComicBookOptions(terms = "원래 이름=").valid)
    }

    @Test fun stripsRoundTripAsOneRgbaImageWithIntactRowBoundaries() {
        val output = ByteArrayOutputStream()
        writeComicPng(output, 2, 3) { put ->
            put(intArrayOf(0xFF123456.toInt(), 0))
            repeat(2) { put(intArrayOf(-1, 0x80010203.toInt())) }
        }
        val input = DataInputStream(ByteArrayInputStream(output.toByteArray()))
        assertEquals(-8552249625308161526L, input.readLong())
        val body = ByteArrayOutputStream()
        while (input.available() > 0) {
            val size = input.readInt()
            val tag = ByteArray(4).also(input::readFully)
            val data = ByteArray(size).also(input::readFully)
            val crc = CRC32().apply { update(tag); update(data) }
            assertEquals(crc.value.toInt(), input.readInt())
            when (String(tag, Charsets.US_ASCII)) {
                "IHDR" -> assertArrayEquals(byteArrayOf(0,0,0,2,0,0,0,3,8,6,0,0,0), data)
                "IDAT" -> body.write(data)
                "IEND" -> assertEquals(0, input.available())
                else -> fail()
            }
        }
        val pixels = InflaterInputStream(body.toByteArray().inputStream()).use { it.readBytes() }
        assertArrayEquals(byteArrayOf(0,18,52,86,-1,0,0,0,0,
            0,-1,-1,-1,-1,1,2,3,-128,0,-1,-1,-1,-1,1,2,3,-128), pixels)
    }

    @Test fun neverPublishesAnIncompletePng() {
        assertThrows(IllegalStateException::class.java) {
            writeComicPng(ByteArrayOutputStream(), 2, 2) { it(intArrayOf(1, 2)) }
        }
    }
}
