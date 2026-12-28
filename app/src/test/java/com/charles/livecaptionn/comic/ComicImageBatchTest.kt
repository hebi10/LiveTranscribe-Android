package com.charles.livecaptionn.comic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ComicImageBatchTest {
    @Test fun importedImagesKeepEdgeDialogueWhileLiveScreenStillExcludesSystemBars() = runTest {
        val edge = listOf(ComicBlock("Go!", 10, 1, 90, 35), ComicBlock("Wait!", 52, 1170, 170, 1200))
        val live = readComicPage("en", 800, 1200, false) { _, _ -> edge }
        val image = readComicPage("en", 800, 1200, false, fullPage = true) { _, _ -> edge }
        assertTrue(live.isEmpty())
        assertEquals(listOf("Go!", "Wait!"), image.map { it.text })
    }

    @Test fun normalPagesKeepTheirSizeAndLargePagesFitTheDecodeBudget() {
        assertEquals(1080 to 1920, comicDecodeSize(1080, 1920))
        assertEquals(1920 to 1080, comicDecodeSize(1920, 1080))
        for ((width, height) in listOf(8000 to 6000, 750 to 16_000, 6000 to 8000)) {
            val (w, h) = comicDecodeSize(width, height)
            assertTrue(w * h <= 4_800_000 && maxOf(w, h) <= 8192 && minOf(w, h) <= 1920)
            assertEquals(width.toDouble() / height, w.toDouble() / h, .001)
        }
    }

    @Test fun aBadImageOrAnEmptyPageDoesNotChangeLaterPageNumbers() = runTest {
        val saved = mutableListOf<Int>()
        val progress = mutableListOf<ComicImageProgress>()
        val result = runComicImageBatch(5, { progress += it }) { page ->
            when (page) {
                2 -> throw java.io.IOException()
                3 -> ImageResult.NO_TEXT
                else -> {
                    saved += page
                    if (page == 4) ImageResult.PARTIAL else ImageResult.SAVED
                }
            }
        }
        assertEquals(listOf(1, 4, 5), saved)
        assertEquals(listOf(1, 2, 3, 4, 5), progress.map { it.processed })
        assertEquals(3, result.saved)
        assertEquals(1, result.partial)
        assertEquals(1, result.empty)
        assertEquals(1, result.failed)
        assertFalse(result.running)
        assertEquals(ImageEnd.COMPLETE, result.end)
    }

    @Test fun providerDenialsBackoffAndWriteFailuresStopTheRemainingPages() = runTest {
        for ((failure, reason) in listOf(
            ComicAuthBlocked() to ImageEnd.AUTH,
            ComicRateLimited(retryAfterMs = 60_000) to ImageEnd.BUSY,
            ComicWriteFailure() to ImageEnd.STORAGE,
        )) {
            val result = runComicImageBatch(9, {}) { page ->
                if (page == 2) throw failure
                check(page == 1)
                ImageResult.SAVED
            }
            assertEquals(reason, result.end)
            assertEquals(1, result.saved)
            assertEquals(1, result.processed)
        }
    }

    @Test fun cancellationStopsBeforeAnotherImageIsRead() = runTest {
        val opened = mutableListOf<Int>()
        try {
            runComicImageBatch(4, {}) { page ->
                opened += page
                if (page == 2) throw CancellationException()
                ImageResult.SAVED
            }
            fail("Cancellation was swallowed")
        } catch (_: CancellationException) {
            assertEquals(listOf(1, 2), opened)
        }
    }

    @Test fun exportWaitsForTheWholePageAndReusesTranslationsAcrossImages() = runTest {
        val blocks = (1..18).map { ComicBlock("Hello $it", it, 10, it + 1, 22) }
        val requests = mutableListOf<Int>()
        val translation = ComicTranslation(true, "en") { _, texts ->
            requests += texts.size
            texts.map { "번역 $it" }
        }
        val pages = mutableListOf<List<ComicBlock>>()
        repeat(2) {
            translation.run(blocks, progressive = false) { pages += it }
        }
        assertEquals(listOf(12, 6), requests)
        assertEquals(listOf(18, 18), pages.map { it.size })
        assertEquals("번역 Hello 18", pages.last().last().text)
    }
}
