package com.charles.livecaptionn.comic

import org.junit.Assert.*
import org.junit.Test

import kotlinx.coroutines.test.runTest

class ComicTranslationTest {
    private val first = ComicBlock("Go!", 10, 40, 80, 100)
    private val second = ComicBlock("Wait!", 110, 40, 180, 100)

    @Test fun oneBatchPerScreenDeduplicatesAndReusesTextAtNewLocations() = runTest {
        val calls = mutableListOf<List<String>>()
        val translator = ComicTranslation(true) { words ->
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

    @Test fun offlineDisplaysCompletedBubblesWithoutWaitingForLast() = runTest {
        val translator = ComicTranslation(false) { listOf("번역 " + it.single()) }
        val counts = mutableListOf<Int>()
        translator.run(listOf(first, second)) { counts += it.size }
        assertEquals(listOf(1, 2), counts)
    }

    @Test fun cancellationNeverPublishesEvenIfProviderReturns() = runTest {
        val job = kotlinx.coroutines.Job()
        val translator = ComicTranslation(true) {
            job.cancel()
            listOf("오래된 결과")
        }
        val result = runCatching { kotlinx.coroutines.withContext(job) {
            translator.run(listOf(first)) { fail() }
        } }
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }
}
