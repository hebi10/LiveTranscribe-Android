package com.charles.livecaptionn.comic

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ComicTranslationTest {
    @Test fun reportedRequestsIncludeBusyAttemptsButDisplayedCountsEveryPosition() = runTest {
        var attempts = 0
        val translator = ComicTranslation("en") { _, texts ->
            if (++attempts == 1) throw ComicRateLimited()
            texts.map { "기다려!" }
        }
        val line = ComicBlock("Wait!", 100, 300, 220, 350)
        val page = listOf(line, line.copy(top = 780, bottom = 830))
        val result = translator.run(page) {}
        assertEquals(2, result.requested)
        assertEquals(1, translator.lastTransfer.received)
        assertEquals(2, result.displayed)
        assertEquals(0, translator.run(page) {}.requested)
        assertEquals(0, translator.lastTransfer.received)
    }

    private val first = ComicBlock("Go!", 10, 40, 80, 100)
    private val second = ComicBlock("Wait!", 110, 40, 180, 100)

    @Test fun missingOnlyRetryKeepsTheSuccessfulLateReplyWhenItsQuestionReturns() = runTest {
        val requests = mutableListOf<List<String>>()
        val translator = ComicTranslation("en") { _, texts ->
            requests += texts
            texts.map { if (it == "Wait!" && requests.size == 2) it else "번역 $it" }
        }
        val question = first.copy(text = "Ready?")
        val reply = second.copy(text = "Yes!")
        val missing = first.copy(text = "Wait!", top = 170, bottom = 230)
        translator.run(listOf(question)) {}
        val partial = translator.run(listOf(reply, missing), refresh = true, missingOnly = true) {}
        assertEquals(1, partial.untranslated)
        val page = listOf(question, reply.copy(left = reply.left + 2), missing)
        var seen = emptyList<ComicBlock>()
        translator.run(page, refresh = true, missingOnly = true) { seen = it }
        assertEquals(listOf(listOf("Ready?"), listOf("Yes!", "Wait!"), listOf("Wait!")), requests)
        assertEquals(page.map { it.copy(text = "번역 " + it.text) }, seen)
    }

    @Test fun lateKanjiUseCurrentPageKanaWithoutSendingTheFirstBubbleAgain() = runTest {
        val requests = mutableListOf<Pair<String, List<String>>>()
        val translator = ComicTranslation("auto") { language, texts ->
            requests += language to texts
            texts.map { "번역" }
        }
        translator.run(listOf(first.copy(text = "またね"))) {}
        val late = listOf(second.copy(text = "手紙"), second.copy(text = "你好", top = 200, bottom = 240))
        translator.run(late, refresh = true, missingOnly = true) {}
        assertEquals(listOf("ja" to listOf("またね"), "ja" to listOf("手紙"), "zh" to listOf("你好")), requests)
    }

    @Test fun automaticTranslationSeparatesCharactersSharedAcrossLanguages() = runTest {
        val translator = ComicTranslation("auto") { language, texts ->
            texts.map { "번역 $language $it" }
        }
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
        assertEquals(listOf("번역 ja 手紙", "번역 ja ここに来て！", "번역 en Go!", "번역 zh 手紙", "번역 zh 你在做什么？"), seen)
    }

    @Test fun retryRefreshesOnlyThisPageWithoutLosingTheRestOfTheCache() = runTest {
        val calls = mutableListOf<List<String>>()
        val translator = ComicTranslation("auto") { language, texts ->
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
        val translator = ComicTranslation("auto") { language, texts ->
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
            val translator = ComicTranslation(choice) { language, texts ->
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
        val translator = ComicTranslation("en") { _, texts ->
            when (++calls) {
                1, 2 -> texts.map { "첫 번역 $it" }
                3 -> texts.map { "새 번역 $it" }
                else -> emptyList()
            }
        }
        val page = List(13) { first.copy(text = "Speech $it") }
        translator.run(page) {}
        val retry = runCatching { translator.run(page, refresh = true) { fail("Unverified page published") } }
        assertTrue(retry.exceptionOrNull() is IllegalStateException)
        var visible = emptyList<ComicBlock>()
        translator.run(page) { visible = it }
        assertEquals(page.map { it.copy(text = "첫 번역 " + it.text) }, visible)
        assertEquals(4, calls)
    }

    @Test fun aFailedMissingOnlyRetryKeepsEverySuccessfulBatchForTheNextRetry() = runTest {
        val page = List(25) { i -> first.copy(text = "Speech $i", top = i) }
        val requests = mutableListOf<List<String>>()
        val translator = ComicTranslation("en") { _, texts ->
            requests += texts
            if (requests.size in listOf(2, 4)) throw java.io.IOException()
            texts.map { "번역 $it" }
        }
        repeat(2) { attempt ->
            val failure = runCatching {
                translator.run(page, refresh = attempt > 0, missingOnly = attempt > 0) {}
            }.exceptionOrNull()
            assertTrue(failure is java.io.IOException)
        }
        var shown = emptyList<ComicBlock>()
        val result = translator.run(page, refresh = true, missingOnly = true) { shown = it }
        assertEquals(listOf(12, 12, 12, 1, 1), requests.map { it.size })
        assertEquals(listOf("Speech 24"), requests.last())
        assertEquals(1, result.requested)
        assertEquals(page.map { it.copy(text = "번역 ${it.text}") }, shown)
    }

    @Test fun repeatedShortRepliesFollowTheirOwnContextAcrossPagesAndWithinOnePage() = runTest {
        val right = second.copy(text = "Right!")
        val turn = first.copy(text = "Which way should I turn?")
        val agreement = first.copy(text = "So we agree on this?")
        val requests = mutableListOf<List<String>>()
        val translator = ComicTranslation("en") { _, texts ->
            requests += texts
            texts.mapIndexed { i, text ->
                when (text) {
                    turn.text -> "어디로 돌죠?"
                    agreement.text -> "우리 의견이 같은 거지?"
                    else -> if (texts.getOrNull(i - 1) == turn.text) "오른쪽!" else "맞아!"
                }
            }
        }
        val a = listOf(turn, right)
        val b = listOf(agreement.copy(top = 210, bottom = 280), right.copy(top = 310, bottom = 380))
        var shown = emptyList<ComicBlock>()
        translator.run(a) { shown = it }
        assertEquals("오른쪽!", shown.last().text)
        translator.run(b) { shown = it }
        assertEquals("맞아!", shown.last().text)
        translator.run(a.map { it.copy(top = it.top + 100, bottom = it.bottom + 100) }) { shown = it }
        assertEquals("오른쪽!", shown.last().text)
        assertEquals(2, requests.size)
        translator.clear()
        translator.run(a + b) { shown = it }
        assertEquals((a + b).map { it.text }, requests.last())
        assertEquals(listOf("오른쪽!", "맞아!"), listOf(shown[1].text, shown[3].text))
        val crop = listOf(b.last().copy(top = 312, bottom = 382))
        val retry = translator.run(crop, refresh = true, missingOnly = true) { shown = it }
        assertEquals(0, retry.requested)
        assertEquals("맞아!", shown.single().text)
    }

    @Test fun shortAnswerStaysWithItsQuestionAtTheBatchBoundary() = runTest {
        val page = List(11) { first.copy(text = "Speech $it") } +
            listOf(first.copy(text = "Where do I turn?"), second.copy(text = "Right!"))
        val requests = mutableListOf<List<String>>()
        val translator = ComicTranslation("en") { _, texts ->
            validateComicInput("en", texts)
            requests += texts
            texts.map { "번역" }
        }
        translator.run(page) {}
        assertEquals(listOf("Where do I turn?", "Right!"), requests.last())
        assertEquals(page.map { it.text }, requests.flatten())
    }

    @Test fun aFullRefreshWithAnInvalidKoreanReplacementDoesNotChangeTheGoodCache() = runTest {
        var calls = 0
        val translator = ComicTranslation("en") { _, _ ->
            if (++calls == 1) listOf("가!", "기다려!") else listOf("가자!", "Hold up!")
        }
        val page = listOf(first, second)
        translator.run(page) {}
        assertEquals(1, translator.run(page, refresh = true) {}.nonKorean)
        var shown = emptyList<ComicBlock>()
        translator.run(page) { shown = it }
        assertEquals(listOf("가!", "기다려!"), shown.map { it.text })
        assertEquals(2, calls)
    }

    @Test fun serverWaitIsNeverOverriddenByThePageBusyRetry() = runTest {
        var calls = 0
        val translator = ComicTranslation("en") { _, _ ->
            calls++
            throw ComicRateLimited(retryAllowed = true, retryAfterMs = 4_000)
        }
        val failure = runCatching { translator.run(listOf(first)) { fail() } }.exceptionOrNull()
        assertTrue(failure is ComicRateLimited)
        assertEquals(1, calls)
        assertEquals(1, translator.lastTransfer.requested)
        assertEquals(0, translator.lastTransfer.received)
    }

    @Test fun multipleBatchesCannotEachSpendThePageBusyRetry() = runTest {
        var calls = 0
        val translator = ComicTranslation("en") { _, texts ->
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

    @Test fun oneBatchPerScreenDeduplicatesAndReusesTextAtNewLocations() = runTest {
        val calls = mutableListOf<List<String>>()
        val translator = ComicTranslation("en") { _, words ->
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
        val translator = ComicTranslation("auto") { language, texts ->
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
        val translator = ComicTranslation("en") { _, texts ->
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
        val translator = ComicTranslation("auto") { language, texts ->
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
        val translator = ComicTranslation("en") { language, texts ->
            comicRequest(language, texts, "c5b5327f-f45c-46ef-b91c-2c9fc7e1b56b")
            batches += texts.size
            texts.map { "번역" + it.first() }
        }
        translator.run(listOf(second, paragraph)) { displays += it }
        assertEquals(listOf(7, 1), batches)
        val short = second.copy(text = "번역W")
        assertEquals(listOf(short), displays.first())
        assertEquals(listOf(short, paragraph.copy(text = "번역a 번역b 번역c 번역d 번역e 번역f 번역g")), displays.last())
        assertEquals(2, displays.size)
    }

    @Test fun cancellationBetweenBatchesNeverSendsTheRestOfTheOldPage() = runTest {
        val page = List(15) { i -> first.copy(text = "Look $i") }
        val job = kotlinx.coroutines.Job()
        var requests = 0
        val translator = ComicTranslation("auto") { _, texts ->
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
        val translator = ComicTranslation("auto") { language, _ ->
            assertEquals("en", language)
            if (++attempts == 1) throw ComicRateLimited()
            listOf("기다려!")
        }
        val results = mutableListOf<String>()
        translator.run(listOf(second)) { results += it.single().text }
        assertEquals(listOf("기다려!"), results)
        assertEquals(2, attempts)
    }

    @Test fun busyPageHasOnlyOneRetryAndRespectsServerBackoff() = runTest {
        for ((retry, expected) in listOf(true to 2, false to 1)) {
            var attempts = 0
            val translator = ComicTranslation("en") { _, _ ->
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
        val translator = ComicTranslation("en") { _, _ ->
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

    @Test fun completedBubblesAreDisplayedBeforeTheFinalBatch() = runTest {
        val translator = ComicTranslation("en") { _, texts -> texts.map { "번역 $it" } }
        val counts = mutableListOf<Int>()
        translator.run(List(13) { first.copy(text = "Speech $it") }) { counts += it.size }
        assertEquals(listOf(12, 13), counts)
    }

    @Test fun cancellationNeverPublishesEvenIfProviderReturns() = runTest {
        val job = kotlinx.coroutines.Job()
        val translator = ComicTranslation("en") { _, _ ->
            job.cancel()
            listOf("오래된 결과")
        }
        val result = runCatching { kotlinx.coroutines.withContext(job) {
            translator.run(listOf(first)) { fail() }
        } }
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }
}
