package com.charles.livecaptionn.comic

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ComicMotionTest {
    @Test fun masksMatchPixelContainmentAtClippedEdgesOverlapsAndNonIntegralScales() {
        for ((width, height) in listOf(1080 to 2220, 1137 to 673, 60 to 84)) {
            val grid = ComicSampleGrid(width, height)
            val mask = BooleanArray(64 * 96)
            val boxes = listOf(
                ComicBox(-1, -5, 120, 180),
                ComicBox(34, 42, width / 2, height / 2),
                ComicBox(width / 3, height / 3, width / 2 + 16, height + 10),
                ComicBox(width - 31, height / 2, width + 1, height),
            )
            boxes.forEach { grid.mark(mask, it.left, it.top, it.right, it.bottom) }
            val edge = minOf(width, height) / 16
            for (row in 0 until 96) for (column in 0 until 64) {
                val x = (2 * column + 1) * width / 128
                val y = (2 * row + 1) * height / 192
                val expected = y in edge until height - edge &&
                    boxes.any { x in it.left until it.right && y in it.top until it.bottom }
                assertEquals(expected, mask[row * 64 + column])
            }
        }
    }

    private val frame = IntArray(1024) { 120 }
    private val moved = IntArray(1024) { if (it % 9 == 0) 230 else 120 }

    @Test fun hidingOrMovingTheClockCannotCreateANewPage() {
        val motion = ComicMotion()
        val mask = BooleanArray(1024) { it % 9 == 0 }
        motion.update(moved, 0, controls = mask)
        val page = requireNotNull(motion.claim(280))
        assertFalse(motion.update(frame, 500))
        assertFalse(motion.update(frame, 650))
        assertFalse(motion.update(moved, 1000, controls = mask))
        assertFalse(motion.update(frame, 1500))
        assertTrue(motion.current(page))
        assertTrue(motion.update(IntArray(1024) { 220 }, 1650, controls = mask))
    }

    @Test fun refreshClaimsOneNewRevisionOnlyAfterTheFreshPageSettles() {
        val motion = ComicMotion()
        motion.update(frame, 0)
        val old = requireNotNull(motion.claim(280))
        motion.refresh(frame, 400)
        assertFalse(motion.current(old))
        assertNull(motion.claim(679))
        val fresh = requireNotNull(motion.claim(680))
        assertNotEquals(old, fresh)
        assertTrue(motion.update(moved, 690))
        assertFalse(motion.current(fresh))
    }

    @Test fun twentyRapidPagesPublishOnlyTheLastOnceItSettles() = runTest {
        for (period in listOf(150L, 400L)) {
            val motion = ComicMotion()
            val rendered = mutableListOf<String>()
            val translator = ComicTranslation("auto") { _, words ->
                withContext(NonCancellable) { delay(500) }
                words.map { "번역 $it" }
            }
            var job: kotlinx.coroutines.Job? = null
            for (i in 1..20) {
                assertTrue(motion.update(if (i % 2 == 1) frame else moved, testScheduler.currentTime))
                job?.cancel()
                job = async {
                    var fresh: Int? = i
                    val blocks = motion.readPage(
                        nowMs = { testScheduler.currentTime },
                        capture = { fresh.also { fresh = null } },
                        recognize = { listOf(ComicBlock("Page $it", 10, 40, 80, 100)) },
                        samePixels = { a, b -> a == b },
                        release = {},
                    ) ?: return@async
                    translator.run(blocks) { rendered += it.single().text }
                }
                delay(period)
            }
            job?.join()
            assertEquals(listOf("번역 Page 20"), rendered)
        }
    }

    @Test fun stillPageOverlapsLocalRecognitionWithSettlingButNeverTranslatesEarly() = runTest {
        val motion = ComicMotion()
        val word = ComicBlock("Go!", 10, 40, 80, 100)
        var pending: ComicBlock? = word
        val released = mutableListOf<ComicBlock>()
        val requests = mutableListOf<Pair<Long, String>>()
        val translator = ComicTranslation(source = "auto") { language, texts ->
            assertEquals("en", language)
            requests += testScheduler.currentTime to texts.single()
            listOf("가!")
        }
        motion.update(frame, 0)
        val blocks = motion.readPage(
            nowMs = { testScheduler.currentTime },
            capture = { pending.also { pending = null } },
            recognize = {
                delay(120)
                listOf(it)
            },
            samePixels = { a, b -> a == b },
            release = { released += it },
        )
        translator.run(requireNotNull(blocks)) { assertEquals("가!", it.single().text) }
        assertEquals(listOf(280L to "Go!"), requests)
        assertEquals(listOf(word), released)
        assertNull(motion.pendingId)
    }

    @Test fun repeatedIdenticalFrameDoesNotRestartSlowRecognition() = runTest {
        val motion = ComicMotion()
        motion.update(frame, 0)
        val word = ComicBlock("Wait!", 10, 40, 80, 100)
        val images = ArrayDeque(listOf(word, word.copy()))
        val released = mutableListOf<ComicBlock>()
        val blocks = motion.readPage(
            nowMs = { testScheduler.currentTime },
            capture = { images.removeFirst() },
            recognize = {
                delay(210)
                listOf(it)
            },
            samePixels = { a, b -> a == b },
            release = { released += it },
        )
        assertEquals(listOf(word), blocks)
        assertEquals(340L, testScheduler.currentTime)
        assertEquals(2, released.size)
        assertNotSame(released[0], released[1])
    }

    @Test fun smallChangeMissedByMotionGridUsesTheLatestTextAndPosition() = runTest {
        val motion = ComicMotion()
        motion.update(frame, 0)
        val original = ComicBlock("15", 10, 40, 80, 100)
        val corrected = original.copy(text = "16", left = 12)
        val images = ArrayDeque(listOf(original, corrected))
        val released = mutableListOf<ComicBlock>()
        val blocks = motion.readPage(
            nowMs = { testScheduler.currentTime },
            capture = { images.removeFirst() },
            recognize = { listOf(it) },
            samePixels = { a, b -> a == b },
            release = { released += it },
        )
        assertEquals(listOf(corrected), blocks)
        assertEquals(setOf(original, corrected), released.toSet())
    }

    @Test fun interruptedPreviewWaitsOutRepeatedShortScrollPauses() = runTest {
        val motion = ComicMotion()
        val reads = mutableListOf<Int>()
        fun readPage(index: Int) = async {
            var pending: Int? = index
            motion.readPage(
                nowMs = { testScheduler.currentTime },
                capture = { pending.also { pending = null } },
                recognize = {
                    reads += it
                    listOf(ComicBlock(it.toString(), 10, 40, 80, 100))
                },
                samePixels = { a, b -> a == b },
                release = {},
            )
        }
        motion.update(frame, 0)
        var job = readPage(0)
        for (i in 1..8) {
            delay(160)
            assertTrue(motion.update(if (i % 2 == 1) moved else frame, testScheduler.currentTime))
            job.cancel()
            job = readPage(i)
        }
        assertEquals("8", job.await()?.single()?.text)
        assertEquals(listOf(0, 8), reads)
        assertEquals(1_560L, testScheduler.currentTime)
    }

    @Test fun motionFoundByFinalCaptureCannotClaimTheNewPage() = runTest {
        val motion = ComicMotion()
        motion.update(frame, 0)
        val blocks = motion.readPage(
            nowMs = { testScheduler.currentTime },
            capture = {
                if (testScheduler.currentTime >= 280) motion.update(moved, testScheduler.currentTime)
                frame
            },
            recognize = { listOf(ComicBlock("Stale", 10, 40, 80, 100)) },
            samePixels = { a, b -> a.contentEquals(b) },
            release = {},
        )
        assertNull(blocks)
        assertNull(motion.claim(559))
        assertNotNull(motion.claim(560))
    }

    @Test fun cancellationDoesNotRecycleBorrowedPixelsOrQueueMultipleRecognitions() = runTest {
        val motion = ComicMotion()
        motion.update(frame, 0)
        val releases = mutableMapOf<String, Long>()
        val reads = mutableMapOf<String, Long>()
        suspend fun read(text: String): List<ComicBlock>? {
            var frame: String? = text
            return motion.readPage(
                nowMs = { testScheduler.currentTime },
                capture = { frame.also { frame = null } },
                recognize = {
                    reads[it] = testScheduler.currentTime
                    // Like a native task that owns the bitmap until completion.
                    if (it == "old") withContext(NonCancellable) { delay(500) }
                    listOf(ComicBlock(it, 10, 40, 80, 100))
                },
                samePixels = { a, b -> a == b },
                release = { releases[it] = testScheduler.currentTime },
            )
        }
        val old = async { read("old") }
        delay(160)
        motion.update(moved, testScheduler.currentTime)
        old.cancel()
        val fresh = read("fresh")
        old.join()
        assertTrue(old.isCancelled)
        assertEquals("fresh", fresh?.single()?.text)
        assertEquals(630L, releases["old"])
        assertTrue(reads.getValue("fresh") >= releases.getValue("old"))
    }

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

    @Test fun emptyRecognitionFollowsNewFramesThatArriveDuringASecondRead() = runTest {
        val motion = ComicMotion()
        motion.update(frame, 0)
        var pending: String? = "first"
        val readFrames = mutableListOf<String>()
        val released = mutableListOf<String>()
        val blocks = motion.readPage(
            nowMs = { testScheduler.currentTime },
            capture = { pending.also { pending = null } },
            recognize = { captured ->
                readFrames += captured
                when (captured) {
                    "first" -> {
                        delay(210)
                        pending = "loading"
                        emptyList()
                    }
                    "loading" -> {
                        delay(210)
                        pending = "dialogue"
                        emptyList()
                    }
                    else -> listOf(ComicBlock("Let's go!", 10, 40, 80, 100))
                }
            },
            samePixels = { a, b -> a == b },
            release = { released += it },
        )
        assertEquals("Let's go!", blocks?.single()?.text)
        assertEquals(listOf("first", "loading", "dialogue"), readFrames)
        assertEquals(readFrames.toSet(), released.toSet())
        assertEquals(readFrames.size, released.size)
    }

    @Test fun animatedEmptyPageReturnsWithoutUnboundedRecognition() = runTest {
        val motion = ComicMotion()
        motion.update(frame, 0)
        var framesCaptured = 0
        var reads = 0
        val result = withTimeoutOrNull(1_500) {
            motion.readPage(
                nowMs = { testScheduler.currentTime },
                capture = { (framesCaptured++ - 1).coerceAtLeast(0) },
                recognize = {
                    reads++
                    delay(210)
                    emptyList()
                },
                samePixels = { a, b -> a == b },
                release = {},
            )
        }
        assertEquals(emptyList<ComicBlock>(), result)
        assertTrue("Only a few recognition attempts per still page", reads in 2..3)
    }

    @Test fun emptyPageRecoversFromSmallTextWithoutFollowingItsOwnHint() {
        val motion = ComicMotion()
        val blank = IntArray(64 * 96) { 255 }
        val line = blank.copyOf().apply { this[2300] = 0 }
        assertTrue(motion.update(blank, 0))
        motion.noDialogue(requireNotNull(motion.claim(280)))
        assertFalse(motion.update(blank, 300))
        assertFalse(motion.update(line, 400, BooleanArray(blank.size) { it == 2300 }))
        assertTrue(motion.update(line, 500))
        assertNull(motion.claim(779))
        val page = requireNotNull(motion.claim(780))
        assertFalse(motion.update(blank, 900))
        assertTrue(motion.current(page))
    }

    @Test fun lateLineBetweenSparseSamplesHasItsOwnBoundsAndIgnoresBothMasks() {
        val beforeMask = ComicBox(400, 300, 520, 340)
        val afterMask = ComicBox(30, 600, 140, 650)
        fun picture(late: Boolean) = ComicLateInk(640, 960, listOf(if (late) afterMask else beforeMask)) { y, row ->
            row.fill(0xffffff)
            if (late) {
                // No 64 x 96 sample falls on one of these pixels.
                if (y in 508..513) for (x in 220..262 step 4) row[x] = 0
                if (y in 300..334) for (x in 400..511 step 4) row[x] = 0
                if (y in 620..636) for (x in 44..103 step 4) row[x] = 0
                if (y in 14..25) for (x in 44..103 step 4) row[x] = 0
                if (y in 710..735) row.fill(0, 552, 578) // A solid blinking badge.
            }
        }
        val before = picture(false)
        assertTrue(before.changes(picture(false)).isEmpty())
        assertEquals(listOf(ComicBox(220, 508, 262, 514)), before.changes(picture(true)))
    }

    @Test fun thinLateStrokesSurviveOnePixelOffsetsWithoutLeakingOddEdgedMasks() {
        val mask = ComicBox(91, 31, 107, 63)
        fun page(offset: Int?) = ComicLateInk(161, 121, listOf(mask)) { y, row ->
            row.fill(0xffffff)
            if (offset != null) {
                if (y in 40..59) for (x in 20..44 step 4) row[x + offset] = 0
                if (y - offset in 82..94 step 4) row.fill(0, 100, 141)
                if (y in 31..62) row.fill(0, 91, 107)
            }
        }
        val original = page(null)
        for (offset in 0..1) {
            val boxes = original.changes(page(offset))
            assertEquals("offset $offset", listOf(ComicBox(100, 82, 142, 96), ComicBox(20, 40, 46, 60)), boxes)
        }
    }

    @Test fun oneSupplementPerClaimEvenIfFramesStopAndNoReadOnANewPage() = runTest {
        val motion = ComicMotion()
        var captures = 0
        suspend fun check(page: Long) = motion.readSupplement(page,
            capture = { captures++; null as String? },
            recognize = { error("No frame to read") },
            release = { error("No frame to release") })
        motion.update(frame, 0)
        val page = requireNotNull(motion.claim(280))
        assertNull(check(page))
        assertTrue(testScheduler.currentTime in 800L..1_200L)
        assertNull(check(page))
        assertEquals(1, captures)
        motion.refresh(frame, 1_500)
        val fresh = requireNotNull(motion.claim(1_780))
        val waiting = async { check(fresh) }
        delay(300)
        motion.update(moved, 2_100)
        assertNull(waiting.await())
        assertEquals(1, captures)
    }

    @Test fun aDelayedReadCannotPublishOrHoldItsImageAfterVisibilityChanges() = runTest {
        val motion = ComicMotion()
        motion.update(frame, 0)
        val page = requireNotNull(motion.claim(280))
        val releases = mutableListOf<String>()
        val answer = motion.readSupplement(page, capture = { "late" }, recognize = {
            motion.reset()
            listOf(ComicBlock("Wait!", 100, 120, 160, 144))
        }, release = { releases += it })
        assertNull(answer)
        assertEquals(listOf("late"), releases)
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
