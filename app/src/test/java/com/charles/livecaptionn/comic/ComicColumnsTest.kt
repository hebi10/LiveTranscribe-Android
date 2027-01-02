package com.charles.livecaptionn.comic

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicColumnsTest {
    private val right = ComicBlock("今すぐ", 430, 210, 460, 303)
    private val middle = ComicBlock("行こう！", 367, 207, 397, 325)
    private val left = ComicBlock("待って。", 303, 216, 333, 333)

    @Test fun ordersStaggeredColumnsInsideOneBalloonBeforeEitherPageDirection() {
        for (language in listOf("ja", "auto")) {
            val result = groupComicText(language, 720, 1500, listOf(middle, left, right))
            for (rtl in listOf(false, true)) {
                assertEquals(listOf("今すぐ行こう！待って。"), result.comicReadingOrder(rtl).map { it.text })
            }
        }
    }

    @Test fun readingDirectionStillAppliesToSeparateBalloonsAndRowsDoNotChain() {
        val far = left.copy(left = 100, right = 130)
        val page = groupComicText("auto", 720, 1500, listOf(far, middle, right))
        assertEquals(listOf("待って。", "今すぐ行こう！"), page.comicReadingOrder(false).map { it.text })
        assertEquals(listOf("今すぐ行こう！", "待って。"), page.comicReadingOrder(true).map { it.text })
        val stairs = listOf(right.copy(bottom = 330), middle.copy(left = 390, right = 420, top = 270, bottom = 390),
            left.copy(left = 350, right = 380, top = 330, bottom = 450))
        assertEquals(2, groupComicText("auto", 720, 1500, stairs).size)
    }

    @Test fun displaysKoreanSentenceBreaksWithoutSplittingTheRequestOrDecimalNumbers() = runTest {
        val close = listOf(right, middle.copy(left = 390, right = 420), left.copy(left = 350, right = 380))
        val page = groupComicText("auto", 720, 1500, close)
        var sent = emptyList<String>()
        val service = ComicTranslation("auto") { _, texts ->
            sent = texts
            listOf("지금 가자! 3.14초만 기다려. “진짜?!”그래.")
        }
        var visible = ""
        repeat(2) {
            service.run(page) { visible = it.single().text }
            assertEquals(listOf("今すぐ行こう！待って。"), sent)
            assertEquals("지금 가자!\n3.14초만 기다려.\n“진짜?!”\n그래.", visible)
        }
    }
}
