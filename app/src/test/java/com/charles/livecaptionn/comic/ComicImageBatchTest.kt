package com.charles.livecaptionn.comic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ComicImageBatchTest {
    @Test fun meteredOriginalsShareThePreviousLanguageButNeverAReservationOrTranslation() = runTest {
        val finishes = mutableListOf<Pair<String, Boolean>>()
        val meter = ImageReservations(listOf("one", "two", "three"), { 5 }) { id, saved ->
            finishes += id to saved
            true
        }
        val requests = mutableListOf<Pair<String, String>>()
        val translator = ComicTranslation("auto") { language, texts ->
            requests += meter.requestId() to language
            texts.map { if (language == "ja") "편지" else "중국어" }
        }
        val label = ComicBlock("手紙", 80, 110, 330, 209)
        val kana = ComicBlock("またね", 80, 530, 330, 630)
        val outputs = mutableListOf<String>()
        val languages = ComicImageLanguages()
        val result = runComicImageBatch(3, {}, meter = meter) { page ->
            val blocks = if (page == 1) listOf(label, kana) else listOf(label)
            languages.translate(page, blocks, translator, metered = true) { outputs += it.first().text }
            ImageResult.SAVED
        }
        assertEquals(ImageEnd.COMPLETE, result.end)
        assertEquals(listOf("one" to "ja", "two" to "ja", "three" to "zh"), requests)
        assertEquals(listOf("편지", "편지", "중국어"), outputs)
        assertEquals(listOf("one" to true, "two" to true, "three" to true), finishes)
    }

    @Test fun retryUsesTheOriginalPrecedingPageAndNeverHintsAnotherSelection() = runTest {
        val languages = ComicImageLanguages()
        val label = listOf(ComicBlock("手紙", 80, 110, 330, 209))
        val calls = mutableListOf<String>()
        fun translator(source: String) = ComicTranslation(source) { language, texts ->
            calls += language
            texts.map { "번역" }
        }
        val first = translator("auto")
        languages.translate(1, listOf(label.single().copy(text = "またね")), first, true) {}
        languages.translate(3, label, first, true) {}
        languages.translate(2, label, translator("auto"), true) {}
        languages.translate(2, label, translator("zh"), true) {}
        ComicImageLanguages().translate(2, label, translator("auto"), true) {}
        assertEquals(listOf("ja", "zh", "ja", "zh", "zh"), calls)
    }

    @Test fun intentionalOriginalsNeedNoRetryButInvalidTranslationsDo() = runTest {
        val result = runComicImageBatch(2, {}) { if (it == 1) ImageResult.ORIGINAL else ImageResult.NO_KOREAN }
        assertEquals(listOf(2), result.retryPages)
        assertEquals(0, result.saved)
        assertTrue(result.summary.contains("원문 유지 1장"))
        assertTrue(result.summary.contains("한국어 없음 1장"))
    }

    @Test fun everyProblemCanBeFoundEvenInALongBatch() = runTest {
        val state = runComicImageBatch(14, {}) { if (it == 2) ImageResult.SAVED else ImageResult.NO_TEXT }
        assertEquals((1..14).filterNot { it == 2 }, state.problemPages)
        assertTrue(state.summary.contains("글자를 찾지 못함"))
    }

    @Test fun longStripsKeepSmallLetteringAtOriginalWidth() {
        for ((w, h) in listOf(750 to 16000, 1080 to 30000, 1920 to 9123)) {
            val strips = comicStrips(w, h)
            assertTrue(strips.size > 1)
            assertEquals(0, strips.first().start)
            assertEquals(h, strips.last().end)
            assertEquals(h, strips.sumOf { it.end - it.start })
            assertTrue(strips.all { (it.bottom - it.top) * w <= 4_800_000 })
            assertTrue(strips.zipWithNext().all { (a, b) -> a.end == b.start && a.bottom > b.top })
        }
        assertTrue(comicStrips(1080, 1920).isEmpty())
    }

    @Test fun interruptedBatchRetriesProblemsOnlyKeepingSourceIndices() = runTest {
        val interrupted = runComicImageBatch(5, {}) {
            when (it) {
                1 -> ImageResult.NO_TEXT
                2 -> ImageResult.PARTIAL
                3 -> ImageResult.SAVED
                else -> throw ComicWriteFailure()
            }
        }
        assertEquals(listOf(1, 2, 4, 5), interrupted.retryPages)
        val called = mutableListOf<Int>()
        val finished = runComicImageBatch(5, {}, interrupted) {
            called += it
            if (it == 2) ImageResult.FAILED else ImageResult.SAVED
        }
        assertEquals(listOf(1, 2, 4, 5), called)
        assertEquals(5, finished.saved)
        assertEquals(1, finished.partial)
        assertEquals(listOf(2), finished.retryPages)
        assertEquals(5, finished.processed)
        assertEquals(4, finished.planned)
        assertEquals(4, finished.attempted)
    }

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
        val translation = ComicTranslation("en") { _, texts ->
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
