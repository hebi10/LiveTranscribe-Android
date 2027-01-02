package com.charles.livecaptionn.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicLayoutTest {
    @Test fun keepsSourcePixelsAlignedWhenTallScreensFitTheExistingPixelBudget() {
        assertEquals(1f, comicCaptureScale(1080, 2424), 0f)
        assertEquals(1f, comicCaptureScale(2424, 1080), 0f)
        assertEquals(2240f / 3200, comicCaptureScale(1440, 3200), 0f)
        assertEquals(1200f / 1600, comicCaptureScale(1600, 1920), 0f)
    }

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
        val box = requireNotNull(source.place(width + 10, 140, 360, 800, emptyList()))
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

    @Test fun overlappingSourcesStillLeaveBothKoreanTranslationsReadable() {
        val previous = ComicBox(20, 40, 170, 140)
        val source = ComicBox(144, 50, 174, 130)
        val next = source.place(100, 92, 360, 800, listOf(previous))
        assertEquals(ComicBox(170, 44, 270, 136), next)
    }

    @Test fun crowdedCornerUsesTheGapBetweenTwoNeighbors() {
        val above = ComicBox(0, 0, 180, 65)
        val left = ComicBox(0, 65, 75, 180)
        val source = ComicBox(60, 55, 90, 85)
        assertEquals(ComicBox(75, 65, 175, 145), source.place(100, 80, 180, 180, listOf(above, left)))
    }

    @Test fun aFullScreenRequiresReflowInsteadOfDrawingOverAnotherTranslation() {
        val source = ComicBox(5, 20, 65, 80)
        assertNull(source.place(100, 80, 180, 180, listOf(ComicBox(0, 0, 180, 120))))
    }

    @Test fun collisionAvoidanceNeverExposesTheOriginalText() {
        val source = ComicBox(144, 50, 174, 130)
        val next = requireNotNull(source.place(100, 92, 360, 800, listOf(ComicBox(20, 40, 170, 140))))
        val backdrop = source.padded(4, 360, 800)
        assertEquals(ComicBox(140, 46, 178, 134), backdrop)
        assertTrue(backdrop.captureMasks(next).any {
            it.left <= source.left && it.right >= source.right && it.top <= source.top && it.bottom >= source.bottom
        })
    }

    @Test fun detachedLabelAndSourceDoNotMaskScrollingInTheGap() {
        val source = ComicBox(0, 10, 40, 75).padded(4, 360, 800)
        val label = ComicBox(90, 30, 148, 64)
        assertEquals(listOf(ComicBox(0, 6, 44, 79), label), source.captureMasks(label))
    }

    @Test fun aShortTranslationDoesNotReserveAnEntireVerticalColumn() {
        val column = ComicBox(90, 50, 110, 250)
        val next = column.place(80, 34, 360, 800, listOf(ComicBox(40, 80, 160, 120)))
        assertEquals(ComicBox(60, 133, 140, 167), next)
    }

    @Test fun twelveNearbyTranslationsStayInsideTheScreenAndApart() {
        val occupied = mutableListOf<ComicBox>()
        repeat(12) { i ->
            val source = ComicBox(155 + i, 280 + i, 175 + i, 390 + i)
            val box = requireNotNull(source.place(90, 60, 360, 720, occupied))
            assertEquals(90, box.width)
            assertEquals(60, box.height)
            assertTrue(box.left >= 0 && box.top >= 0 && box.right <= 360 && box.bottom <= 720)
            assertTrue(occupied.all { it.right <= box.left || it.left >= box.right ||
                it.bottom <= box.top || it.top >= box.bottom })
            occupied += box
        }
    }

    @Test fun densePagesReflowAllLabelsEvenWhenTheirSourceIsAtTheSameEdge() {
        for ((width, height) in listOf(360 to 800, 800 to 360)) {
            val source = ComicBox(width - 20, height - 80, width, height)
            val slots = comicReadingSlots(12, width, height, 54)
            assertEquals(12, slots.size)
            val labels = slots.map { source.centered(it.width, 54, it) }
            for ((index, label) in labels.withIndex()) {
                assertTrue(label.height == 54 && label.width > 0)
                assertTrue(label.left >= 0 && label.top >= 0 && label.right <= width && label.bottom <= height)
                assertTrue(labels.take(index).all { it.right <= label.left || it.left >= label.right ||
                    it.bottom <= label.top || it.top >= label.bottom })
            }
        }
    }
}
