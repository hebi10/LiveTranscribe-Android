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

    @Test fun nextPageRecoversWhenThePreviousRequestIsStillFinishing() = runTest {
        var attempts = 0
        val translator = ComicTranslation(true) {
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
            val translator = ComicTranslation(online) {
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
        val translator = ComicTranslation(true) {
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
