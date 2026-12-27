package com.charles.livecaptionn.comic

import com.charles.livecaptionn.translation.TranslationRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ComicTranslationTest {
    private val first = ComicBlock("Go!", 10, 40, 80, 100)
    private val second = ComicBlock("Wait!", 110, 40, 180, 100)

    @Test fun automaticOfflineTranslationUsesEachPagesLanguageAndSeparatesSharedCharacters() = runTest {
        val repository = object : TranslationRepository {
            override suspend fun translate(text: String, sourceCode: String, targetCode: String,
                                           autoDetect: Boolean): String {
                assertEquals("ko", targetCode)
                assertFalse(autoDetect)
                return "$sourceCode $text"
            }
        }
        val translator = offlineComicTranslation(this, repository, "auto")
        val shared = first.copy(text = "手紙")
        val seen = mutableListOf<String>()
        for (page in listOf(
            listOf(shared, second.copy(text = "ここに来て！")),
            listOf(first),
            listOf(shared, second.copy(text = "你在做什么？"))
        )) {
            var result = emptyList<ComicBlock>()
            translator.run(page) { result = it }
            seen += result.map { it.text }
        }
        assertEquals(listOf("ja 手紙", "ja ここに来て！", "en Go!", "zh 手紙", "zh 你在做什么？"), seen)
    }

    @Test fun retryRefreshesOnlyThisPageWithoutLosingTheRestOfTheCache() = runTest {
        val calls = mutableListOf<List<String>>()
        val translator = ComicTranslation(true, "auto") { language, texts ->
            assertEquals("en", language)
            calls += texts
            texts.map { if (it == "Wait!") "잠깐!" else if (calls.size == 1) "가!" else "가자!" }
        }
        translator.run(listOf(first, second)) {}
        val duplicate = first.copy(left = 220, right = 290)
        val retried = mutableListOf<List<ComicBlock>>()
        translator.run(listOf(first, duplicate), refresh = true) { retried += it }
        assertEquals(listOf(first.copy(text = "가자!"), duplicate.copy(text = "가자!")), retried.single())
        translator.run(listOf(first, second)) { assertEquals(listOf("가자!", "잠깐!"), it.map { b -> b.text }) }
        assertEquals(listOf(listOf("Go!", "Wait!"), listOf("Go!")), calls)
    }

    @Test fun automaticOnlineTranslationResolvesEveryPageBeforeCallingTheTransport() = runTest {
        val calls = mutableListOf<Pair<String, List<String>>>()
        val translator = ComicTranslation(true, "auto") { language, texts ->
            calls += language to texts
            texts.map { "번역" }
        }
        val pages = listOf("ja" to "ここに来て！", "en" to "Wait for me!", "zh" to "你在做什么？")
        for ((_, text) in pages) {
            translator.run(listOf(first.copy(text = text), second.copy(text = text))) {
                assertEquals(listOf("번역", "번역"), it.map { block -> block.text })
            }
        }
        translator.run(listOf(first.copy(text = "123…"))) { fail("A number is not a language") }
        assertEquals(pages.map { (language, text) -> language to listOf(text) }, calls)
    }

    @Test fun manualSelectionOverridesHanOnlyDefaultAndUnrecognizedPagesStayLocal() = runTest {
        val kanji = first.copy(text = "手紙")
        val requests = mutableListOf<Pair<String, List<String>>>()
        for (choice in listOf("auto", "ja")) {
            val translator = ComicTranslation(true, choice) { language, texts ->
                requests += language to texts
                texts.map { "번역" }
            }
            if (choice == "auto") {
                translator.run(listOf(first.copy(text = "123…"))) { fail("Published an unknown page") }
            }
            translator.run(listOf(kanji)) {}
        }
        assertEquals(listOf("zh" to listOf("手紙"), "ja" to listOf("手紙")), requests)
    }

    @Test fun invalidSecondRetryBatchKeepsTheLastGoodTranslation() = runTest {
        var calls = 0
        val translator = ComicTranslation(false, "en") { _, _ ->
            when (++calls) {
                1 -> listOf("가!")
                2 -> listOf("기다려!")
                3 -> listOf("가자!")
                else -> emptyList()
            }
        }
        val page = listOf(first, second)
        translator.run(page) {}
        val retry = runCatching { translator.run(page, refresh = true) { fail("Unverified page published") } }
        assertTrue(retry.exceptionOrNull() is IllegalStateException)
        translator.run(page) { assertEquals(listOf("가!", "기다려!"), it.map { b -> b.text }) }
        assertEquals(4, calls)
    }

    @Test fun serverWaitIsNeverOverriddenByThePageBusyRetry() = runTest {
        var calls = 0
        val translator = ComicTranslation(true, "en") { _, _ ->
            calls++
            throw ComicRateLimited(retryAllowed = true, retryAfterMs = 4_000)
        }
        val failure = runCatching { translator.run(listOf(first)) { fail() } }.exceptionOrNull()
        assertTrue(failure is ComicRateLimited)
        assertEquals(1, calls)
    }

    @Test fun multipleBatchesCannotEachSpendThePageBusyRetry() = runTest {
        var calls = 0
        val translator = ComicTranslation(true, "en") { _, texts ->
            if (++calls != 2) throw ComicRateLimited()
            texts.map { "번역" }
        }
        val visible = mutableListOf<Int>()
        val page = List(13) { i -> first.copy(text = "Go $i!") }
        val result = runCatching { translator.run(page) { visible += it.size } }
        assertTrue(result.exceptionOrNull() is ComicRateLimited)
        assertEquals(3, calls)
        assertEquals(listOf(12), visible)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun offlineModelLoadsDuringRecognitionWithoutTranslatingAnyDraft() = runTest {
        var ready = false
        val translated = mutableListOf<String>()
        val repository = object : TranslationRepository {
            override suspend fun prewarm(sourceCode: String, targetCode: String) {
                assertEquals("ja", sourceCode)
                assertEquals("ko", targetCode)
                delay(250)
                ready = true
            }

            override suspend fun translate(text: String, sourceCode: String, targetCode: String,
                                           autoDetect: Boolean): String {
                if (!ready) prewarm(sourceCode, targetCode)
                translated += text
                return "안 돼!"
            }
        }
        val translator = offlineComicTranslation(this, repository, "ja")
        delay(280)
        assertTrue(translated.isEmpty())
        translator.run(listOf(first.copy(text = "ダメ！"))) {
            assertEquals("안 돼!", it.single().text)
        }
        assertEquals(listOf("ダメ！"), translated)
        assertEquals(280L, testScheduler.currentTime)
    }

    @Test fun failedWarmupStillLetsTheFirstConfirmedTextLoadTheModel() = runTest {
        var attempted = false
        val repository = object : TranslationRepository {
            override suspend fun prewarm(sourceCode: String, targetCode: String) {
                attempted = true
                error("model unavailable during warmup")
            }

            override suspend fun translate(text: String, sourceCode: String, targetCode: String,
                                           autoDetect: Boolean): String {
                check(attempted && !autoDetect)
                assertEquals("en" to "ko", sourceCode to targetCode)
                return "가!"
            }
        }
        val translator = offlineComicTranslation(this, repository, "en")
        delay(280)
        val results = mutableListOf<String>()
        translator.run(listOf(first)) { results += it.single().text }
        assertEquals(listOf("가!"), results)
    }

    @Test fun oneBatchPerScreenDeduplicatesAndReusesTextAtNewLocations() = runTest {
        val calls = mutableListOf<List<String>>()
        val translator = ComicTranslation(true, "en") { _, words ->
            calls += words
            words.map { if (it == first.text) "가!" else "기다려!" }
        }
        val screens = mutableListOf<List<ComicBlock>>()
        translator.run(listOf(first, second, first.copy(top = 120))) { screens += it }
        assertEquals(listOf(listOf("Go!", "Wait!")), calls)
        assertEquals(listOf("가!", "기다려!", "가!"), screens.single().map { it.text })
        translator.run(listOf(first.copy(top = 200))) { screens += it }
        assertEquals(200, screens.last().single().top)
        assertEquals(1, calls.size)
    }

    @Test fun longPageUsesValidSequentialRequestsAndKeepsEarlierBubbles() = runTest {
        val page = List(20) { i -> first.copy(text = ('a' + i).toString().repeat(160), top = i) }
        val requests = mutableListOf<Int>()
        val visible = mutableListOf<List<ComicBlock>>()
        val translator = ComicTranslation(true, "auto") { language, texts ->
            assertEquals("en", language)
            comicRequest(language, texts, "c5b5327f-f45c-46ef-b91c-2c9fc7e1b56b")
            requests += texts.size
            texts.map { "번역 " + it.first() }
        }
        translator.run(page) { visible += it }
        assertEquals(listOf(7, 7, 6), requests)
        assertEquals(listOf(7, 14, 20), visible.map { it.size })
        assertEquals(page.map { it.copy(text = "번역 " + it.text.first()) }, visible.last())
    }

    @Test fun activePageOutlivesTheSessionCacheAndPreservesDuplicatePositions() = runTest {
        val page = List(165) { i -> first.copy(text = "Hello $i", top = i) } + first.copy(text = "Hello 0", top = 999)
        val sent = mutableListOf<String>()
        var last = emptyList<ComicBlock>()
        val translator = ComicTranslation(true, "en") { _, texts ->
            assertTrue(texts.size in 1..12)
            sent.addAll(texts)
            texts.map { "번역 $it" }
        }
        translator.run(page) { last = it }
        assertEquals(165, sent.size)
        assertEquals(page.map { it.copy(text = "번역 " + it.text) }, last)
    }

    @Test fun longDialogueReturnsToOneBoxWithoutSplittingAnEmojiOrHidingHalfTheText() = runTest {
        val paragraph = first.copy(text = "あ".repeat(179) + "😀" + "い".repeat(45))
        val sent = mutableListOf<String>()
        val visible = mutableListOf<List<ComicBlock>>()
        val translator = ComicTranslation(true, "auto") { language, texts ->
            assertEquals("ja", language)
            comicRequest(language, texts, "c5b5327f-f45c-46ef-b91c-2c9fc7e1b56b")
            sent.addAll(texts)
            texts.map { if (it.startsWith("あ")) "첫 문장." else "끝 문장." }
        }
        translator.run(listOf(paragraph)) { visible += it }
        assertEquals(listOf("あ".repeat(179), "😀" + "い".repeat(45)), sent)
        assertEquals(listOf(paragraph.copy(text = "첫 문장. 끝 문장.")), visible.single())
    }

    @Test fun multiRequestParagraphShowsOnlyWhenEveryPieceIsReady() = runTest {
        val text = ('a'..'g').joinToString("") { it.toString().repeat(179) + "." }
        val paragraph = first.copy(text = text)
        val batches = mutableListOf<Int>()
        val displays = mutableListOf<List<ComicBlock>>()
        val translator = ComicTranslation(true, "en") { language, texts ->
            comicRequest(language, texts, "c5b5327f-f45c-46ef-b91c-2c9fc7e1b56b")
            batches += texts.size
            texts.map { it.first().toString() }
        }
        translator.run(listOf(second, paragraph)) { displays += it }
        assertEquals(listOf(7, 1), batches)
        val short = second.copy(text = "W")
        assertEquals(listOf(short), displays.first())
        assertEquals(listOf(short, paragraph.copy(text = "a b c d e f g")), displays.last())
        assertEquals(2, displays.size)
    }

    @Test fun cancellationBetweenBatchesNeverSendsTheRestOfTheOldPage() = runTest {
        val page = List(15) { i -> first.copy(text = "Look $i") }
        val job = kotlinx.coroutines.Job()
        var requests = 0
        val translator = ComicTranslation(true, "auto") { _, texts ->
            requests++
            texts.map { "번역" }
        }
        val result = runCatching {
            kotlinx.coroutines.withContext(job) {
                translator.run(page) { job.cancel() }
            }
        }
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(1, requests)
    }

    @Test fun nextPageRecoversWhenThePreviousRequestIsStillFinishing() = runTest {
        var attempts = 0
        val translator = ComicTranslation(true, "auto") { language, _ ->
            assertEquals("en", language)
            if (++attempts == 1) throw ComicRateLimited()
            listOf("기다려!")
        }
        val results = mutableListOf<String>()
        translator.run(listOf(second)) { results += it.single().text }
        assertEquals(listOf("기다려!"), results)
        assertEquals(2, attempts)
    }

    @Test fun busyPageHasOnlyOneRetryAndNeverRetriesAServerBackoffOrOffline() = runTest {
        for ((online, retry, expected) in listOf(
            Triple(true, true, 2), Triple(true, false, 1), Triple(false, true, 1)
        )) {
            var attempts = 0
            val translator = ComicTranslation(online, "en") { _, _ ->
                attempts++
                throw ComicRateLimited(retry)
            }
            val failure = runCatching { translator.run(listOf(first)) { fail() } }
            assertTrue(failure.exceptionOrNull() is ComicRateLimited)
            assertEquals(expected, attempts)
        }
    }

    @Test fun movingDuringBackoffDoesNotResendStaleDialogue() = runTest {
        var attempts = 0
        val translator = ComicTranslation(true, "en") { _, _ ->
            attempts++
            throw ComicRateLimited()
        }
        val work = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            translator.run(listOf(first)) { fail() }
        }
        assertTrue(work.isActive)
        work.cancel()
        work.join()
        assertEquals(1, attempts)
    }

    @Test fun offlineDisplaysCompletedBubblesWithoutWaitingForLast() = runTest {
        val translator = ComicTranslation(false, "en") { _, texts -> listOf("번역 " + texts.single()) }
        val counts = mutableListOf<Int>()
        translator.run(listOf(first, second)) { counts += it.size }
        assertEquals(listOf(1, 2), counts)
    }

    @Test fun cancellationNeverPublishesEvenIfProviderReturns() = runTest {
        val job = kotlinx.coroutines.Job()
        val translator = ComicTranslation(true, "en") { _, _ ->
            job.cancel()
            listOf("오래된 결과")
        }
        val result = runCatching { kotlinx.coroutines.withContext(job) {
            translator.run(listOf(first)) { fail() }
        } }
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }
}
