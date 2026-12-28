package com.charles.livecaptionn.comic

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import org.junit.Assert.*
import org.junit.Test

class ComicStripTest {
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
