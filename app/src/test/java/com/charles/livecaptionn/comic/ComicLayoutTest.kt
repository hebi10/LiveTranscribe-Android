package com.charles.livecaptionn.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicLayoutTest {
    @Test fun verticalKoreanTranslationPrefersWholeWordsWhenRoomRemains() {
        assertEquals("이제\n도착할\n거예요", comicWrap("이제 도착할 거예요") { it.length <= 4 })
        assertEquals("서둘러!", comicWrap("서둘러!") { it.length <= 4 })
        assertEquals("한 글자\n다음", comicWrap("한 글자 다음") { it.length <= 4 })
    }

    @Test fun fullDisplayProjectionIncludesSystemBarsAndCoversFractionalEdges() {
        val capture = ComicBox(31, 51, 119, 205)
        val screen = requireNotNull(capture.project(720, 1600, 1080, 2400))
        assertEquals(ComicBox(46, 76, 179, 308), screen)
        assertEquals(ComicBox(30, 50, 120, 206), screen.project(1080, 2400, 720, 1600))
        assertEquals(ComicBox(0, 0, 2400, 1080),
            ComicBox(-5, -2, 1602, 735).project(1600, 720, 2400, 1080))
    }

    @Test fun invalidOrInvisibleSourcesDoNotMaskUnrelatedPixels() {
        assertNull(ComicBox(30, 10, 30, 150).project(360, 800, 1080, 2400))
        assertNull(ComicBox(-60, 10, -1, 80).project(360, 800, 1080, 2400))
        assertNull(ComicBox(1, 10, 20, 80).project(0, 800, 1080, 2400))
        assertNull(ComicBox(1, 10, 20, 80).project(360, 800, 1080, 0))
    }

    @Test fun narrowVerticalSourceWidensForKoreanWithoutChangingItsCentre() {
        val source = ComicBox(170, 60, 190, 190)
        val width = source.textWidth(characters = 9, em = 15f, available = 350)
        assertTrue(width >= 60)
        val box = source.place(width + 10, 140, 360, 800, emptyList())
        assertTrue(kotlin.math.abs(360 - box.left - box.right) <= 1)
        assertEquals(250, box.top + box.bottom)
        assertEquals(330, ComicBox(15, 10, 345, 70).textWidth(9, 15f, 350))
        assertEquals(120, source.textWidth(120, 24f, 120))
    }

    @Test fun letteringStaysOnScreenAtTheRightAndBottomEdges() {
        val source = ComicBox(332, 700, 360, 800)
        assertEquals(ComicBox(230, 690, 360, 800), source.place(130, 110, 360, 800, emptyList()))
        assertEquals(ComicBox(0, 0, 360, 800), source.place(460, 950, 360, 800, emptyList()))
    }

    @Test fun nearbyLetteringMovesOnlyFarEnoughToAvoidThePreviousBubble() {
        val previous = ComicBox(40, 40, 150, 170)
        val source = ComicBox(172, 54, 202, 150)
        val box = source.place(110, 120, 360, 800, listOf(previous))
        assertEquals(ComicBox(150, 42, 260, 162), box)
        assertEquals(ComicBox(132, 42, 242, 162),
            source.place(110, 120, 360, 800, listOf(ComicBox(10, 10, 80, 50))))
    }

    @Test fun collisionAvoidanceNeverExposesTheOriginalText() {
        val source = ComicBox(144, 50, 174, 130)
        val next = source.place(100, 92, 360, 800, listOf(ComicBox(20, 40, 170, 140)))
        assertTrue(next.left <= source.left && next.right >= source.right)
        assertTrue(next.top <= source.top && next.bottom >= source.bottom)
        assertEquals(144, next.left)
    }
}
