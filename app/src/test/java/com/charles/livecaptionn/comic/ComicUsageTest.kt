package com.charles.livecaptionn.comic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ComicUsageTest {
    private val first = "12345678-1234-4123-8abc-0123456789ab"
    private val second = "87654321-4321-4321-bcde-9876543210ab"

    @Test fun readingStartsOnVisibleTranslationAndPausesOnFailureOrLossOfVisibility() {
        val clock = ComicReadingTime(0, metered = true)
        clock.visible(true, 10)
        assertNull(clock.pulse(1_000))
        assertEquals(0L, clock.used(1_000))
        clock.translated(1_100)
        assertEquals(true, clock.pulse(1_100))
        clock.translated(3_100)
        assertNull(clock.pulse(6_099))
        assertEquals(true, clock.pulse(6_100))
        clock.failed(true, 7_100)
        assertEquals(false, clock.pulse(7_100))
        clock.failed(false, 8_100)
        assertNull(clock.pulse(20_000))
        assertEquals(6_000L, clock.used(20_000))
        clock.translated(20_000)
        assertEquals(true, clock.pulse(20_000))
        clock.visible(false, 20_200)
        assertEquals(false, clock.pulse(20_200))
        clock.translated(21_000)
        clock.visible(true, 22_000)
        assertNull(clock.pulse(22_000))
        clock.translated(22_100)
        assertEquals(true, clock.pulse(22_100))
        clock.pause(true, 22_500)
        assertEquals(false, clock.pulse(22_500))
        assertEquals(6_600L, clock.used(65_000))
    }

    @Test fun scrollingClearsThePreviousPageBeforeTheNextOcrEvenWithStalePlacement() {
        val clock = ComicReadingTime(0, metered = true)
        val sent = mutableListOf<Boolean>()
        fun dialogue(at: Long, hasLines: Boolean, placed: Int) {
            clock.dialogueChanged(at, hasLines, placed) { blank ->
                clock.pulse(at, blank)?.let { sent += it }
            }
        }
        clock.visible(true, 0)
        clock.requested()
        dialogue(500, true, 1)
        // ComicFrames invalidates the dialogue before hiding the previous overlay.
        for (at in 1_000L..71_000L step 1_000L) {
            clock.changed(at)
            dialogue(at, false, 1)
            assertFalse(clock.ownsPulse(500))
            assertNull(clock.pulse(at))
            assertFalse(clock.pauseIfIdle(at))
        }
        assertEquals(listOf(true, false), sent)
        assertEquals(500L, clock.used(71_000))
        clock.requested()
        dialogue(71_500, true, 0)
        assertEquals(listOf(true, false, false), sent)
        dialogue(72_000, true, 1)
        assertEquals(listOf(true, false, false, true), sent)
        assertEquals(1_500L, clock.used(73_000))
    }

    @Test fun aPauseCanReleaseAPendingFirstPageBeforeAnyChargeableDisplay() {
        val clock = ComicReadingTime(0, metered = true)
        clock.visible(true, 1)
        clock.requested()
        assertNull(clock.pulse(2))
        clock.pause(true, 3)
        assertEquals(false, clock.pulse(3))
        assertNull(clock.pulse(4))
        clock.pause(false, 5)
        clock.requested()
        assertEquals(false, clock.pulse(6, blank = true))
        assertNull(clock.pulse(7, blank = true))
        assertEquals(0L, clock.used(10_000))
    }

    @Test fun aConfirmedBlankPageStopsCountingUntilAnotherVisibleTranslation() {
        val clock = ComicReadingTime(0, metered = true)
        clock.visible(true, 10)
        clock.translated(500)
        assertEquals(true, clock.pulse(500))
        clock.changed(1_000)
        clock.translated(2_500, false)
        assertEquals(false, clock.pulse(2_500))
        assertFalse(clock.ownsPulse(500))
        assertEquals(2_000L, clock.used(5_500))
        assertNull(clock.pulse(5_500))
        clock.translated(7_500)
        assertEquals(true, clock.pulse(7_500))
        assertTrue(clock.ownsPulse(7_500))
        assertEquals(3_000L, clock.used(8_500))
    }

    @Test fun onlyRealPageMovementOrResumingResetsTheIdleDeadline() {
        val clock = ComicReadingTime(0, metered = true)
        clock.visible(true, 10)
        clock.changed(1_000)
        clock.translated(2_000)
        clock.visible(true, 45_000)
        clock.translated(60_000)
        assertFalse(clock.pauseIfIdle(60_999))
        assertTrue(clock.pauseIfIdle(61_000))
        assertFalse(clock.reading)
        assertFalse(clock.pauseIfIdle(61_001))
        clock.pause(false, 85_000)
        assertFalse(clock.pauseIfIdle(85_000))
        assertNull(clock.pulse(85_000))
        clock.translated(85_500)
        assertEquals(true, clock.pulse(85_500))
        val legacy = ComicReadingTime(0)
        legacy.visible(true, 1_000)
        assertFalse(legacy.pauseIfIdle(150_000))
        assertEquals(149_000L, legacy.used(150_000))
        assertNull(legacy.pulse(150_000))
    }

    @Test fun eachOriginalUsesOneIdAcrossOcrBatchesAndOnlySavedPagesConsumeQuota() = runTest {
        val finishes = mutableListOf<Pair<String, Boolean>>()
        val meter = ImageReservations(listOf(first, second), { 1 }) { id, saved ->
            finishes += id to saved
            true
        }
        val ids = mutableListOf<String>()
        val result = runComicImageBatch(2, {}, meter = meter) { page ->
            repeat(3) { ids += meter.requestId() }
            if (page == 1) ImageResult.NO_KOREAN else ImageResult.SAVED
        }
        assertEquals(listOf(first, first, first, second, second, second), ids)
        assertEquals(listOf(first to false, second to true), finishes)
        assertEquals(1, result.saved)
    }

    @Test fun noTextOpensNoReservationAndStorageFailureReleasesOne() = runTest {
        val finishes = mutableListOf<Pair<String, Boolean>>()
        val meter = ImageReservations(listOf(first, second), { 5 }) { id, saved ->
            finishes += id to saved
            true
        }
        val result = runComicImageBatch(2, {}, meter = meter) {
            if (it == 1) return@runComicImageBatch ImageResult.NO_TEXT
            meter.requestId()
            throw ComicWriteFailure()
        }
        assertEquals(ImageEnd.STORAGE, result.end)
        assertEquals(listOf(second to false), finishes)
        assertEquals(0, result.saved)
    }

    @Test fun quotaIsRecheckedAfterSavingAndExistingPartialCanRetryWithItsOwnId() = runTest {
        var left = 1
        val ids = mutableListOf<String>()
        val meter = ImageReservations(listOf(first, second), { left }) { _, _ -> left = 0; true }
        val result = runComicImageBatch(2, {}, meter = meter) {
            ids += meter.requestId()
            ImageResult.PARTIAL
        }
        assertEquals(ImageEnd.QUOTA, result.end)
        assertEquals(1, result.saved)
        val retried = runComicImageBatch(2, {}, result, meter) {
            ids += meter.requestId()
            ImageResult.SAVED
        }
        assertEquals(1, retried.saved)
        assertEquals(0, retried.partial)
        assertEquals(listOf(first, first), ids)
    }

    @Test fun reachingTheLimitDoesNotHideAnAlreadySavedPartialBehindANewPage() = runTest {
        val previous = ComicImageProgress(total = 2, results = mapOf(1 to ImageResult.NO_TEXT, 2 to ImageResult.PARTIAL))
        val completed = mutableListOf<String>()
        val meter = ImageReservations(listOf(first, second), { 0 }) { id, _ -> completed += id; true }
        val retried = runComicImageBatch(2, {}, previous, meter) {
            meter.requestId()
            ImageResult.SAVED
        }
        assertEquals(listOf(second), completed)
        assertEquals(ImageEnd.QUOTA, retried.end)
        assertEquals(listOf(1), retried.retryPages)
    }

    @Test fun lostSaveAcknowledgementIsRetriedWithExactlyTheSameId() = runTest {
        val finishes = mutableListOf<Pair<String, Boolean>>()
        val meter = ImageReservations(listOf(first), { 1 }) { id, saved ->
            finishes += id to saved
            finishes.size == 2
        }
        val result = runComicImageBatch(1, {}, meter = meter) {
            meter.requestId()
            ImageResult.SAVED
        }
        assertEquals(ImageEnd.COMPLETE, result.end)
        assertEquals(1, result.saved)
        assertEquals(listOf(first to true, first to true), finishes)
    }

    @Test fun unknownLimitOrUnconfirmedSettlementCannotStartTheNextPage() = runTest {
        val unknown = ImageReservations(listOf(first), { null }) { _, _ -> true }
        val blocked = runComicImageBatch(1, {}, meter = unknown) { error("cannot start") }
        assertEquals(ImageEnd.SETTLEMENT, blocked.end)
        assertEquals(0, blocked.processed)
        val meter = ImageReservations(listOf(first, second), { 5 }) { _, _ -> false }
        val result = runComicImageBatch(2, {}, meter = meter) {
            meter.requestId()
            ImageResult.SAVED
        }
        assertEquals(ImageEnd.SETTLEMENT, result.end)
        assertEquals(1, result.saved)
        assertEquals(listOf(2), result.retryPages)
    }

    @Test fun cancellationReleasesTheReservationAndPropagates() = runTest {
        val finishes = mutableListOf<Pair<String, Boolean>>()
        val meter = ImageReservations(listOf(first), { 5 }) { id, saved ->
            finishes += id to saved
            true
        }
        try {
            runComicImageBatch(1, {}, meter = meter) {
                meter.requestId()
                throw CancellationException()
            }
            fail("Cancellation swallowed")
        } catch (_: CancellationException) {
            assertEquals(listOf(first to false), finishes)
        }
    }
}
