package com.charles.livecaptionn.comic

import org.junit.Assert.*
import org.junit.Test

class ComicMotionTest {
    private val frame = IntArray(1024) { 120 }
    private val moved = IntArray(1024) { if (it % 9 == 0) 230 else 120 }

    @Test fun firstPageWaitsForQuietAndRunsOnlyOnceWithNoNewFrames() {
        val motion = ComicMotion()
        assertTrue(motion.update(frame, 0))
        assertFalse(motion.update(frame, 180))
        assertNull(motion.claim(279))
        val id = requireNotNull(motion.claim(280))
        assertTrue(motion.current(id))
        assertNull(motion.claim(1_500))
    }

    @Test fun movementInvalidatesInFlightResultImmediatelyIncludingAfterScrollingBack() {
        val motion = ComicMotion()
        motion.update(frame, 10)
        val old = requireNotNull(motion.claim(290))
        assertTrue(motion.update(moved, 430))
        assertFalse(motion.current(old))
        assertTrue(motion.update(frame, 580))
        assertNull(motion.claim(850))
        val latest = requireNotNull(motion.claim(860))
        assertNotEquals(latest, old)
        motion.reset()
        assertFalse(motion.current(latest))
        assertNull(motion.claim(5000))
    }

    @Test fun overlayAndMinorNoiseDoNotLoopButChangesOutsideStillCancel() {
        val motion = ComicMotion()
        motion.update(frame, 0)
        val page = requireNotNull(motion.claim(280))
        val covered = BooleanArray(1024) { it % 9 == 0 }
        assertFalse(motion.update(moved, 310, covered))
        assertFalse(motion.update(IntArray(1024) { 124 }, 410))
        assertTrue(motion.current(page))
        assertTrue(motion.update(IntArray(1024) { 210 }, 540, covered))
    }

    @Test fun smallAnimatedBadgeCannotStarveRecognitionOrCancelTheResult() {
        val motion = ComicMotion()
        val page = IntArray(64 * 96) { 220 }
        val blink = page.copyOf().apply {
            for (row in 3..7) for (col in 58..60) this[row * 64 + col] = 0
        }
        assertTrue(motion.update(page, 0))
        assertFalse(motion.update(blink, 200))
        val revision = requireNotNull(motion.claim(280))
        for (i in 2..25) assertFalse(motion.update(if (i % 2 == 0) page else blink, i * 200L))
        assertTrue(motion.current(revision))
        // A drag can move sparse ink across distant parts of a mostly white page.
        val scroll = page.copyOf().apply { repeat(15) { this[(it + 8) * 64 + 32] = 0 } }
        assertTrue(motion.update(scroll, 5100))
        assertFalse(motion.current(revision))
    }

    @Test fun slowDriftAccumulatesRelativeToLastAcceptedImage() {
        val motion = ComicMotion()
        motion.update(frame, 1)
        for (level in 121..132) assertFalse(motion.update(IntArray(1024) { level }, 50))
        assertTrue(motion.update(IntArray(1024) { 175 }, 170))
    }

    @Test fun cacheOnlyKeepsSuccessfulResultsForThisSessionAndEvictsLeastRecent() {
        val cache = ComicMemory(2)
        cache.put("one", "하나")
        cache.put("two", "둘")
        assertEquals("하나", cache["one"])
        cache.put("three", "셋")
        assertNull(cache["two"])
        cache.put("lost", " ")
        assertNull(cache["lost"])
        cache.clear()
        assertNull(cache["one"])
    }
}
