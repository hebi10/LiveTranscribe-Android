package com.charles.livecaptionn.comic

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic reference document 021, text boxes at 1080 × 1920. No screenshots or live provider. */
class ComicReferencePagesTest {
    private fun pages(): Map<Int, List<ComicBlock>> {
        val stream = checkNotNull(javaClass.getResourceAsStream("/comic/qa-021.tsv"))
        return stream.bufferedReader().useLines { lines ->
            lines.drop(1).map { it.split('\t') }.groupBy({ it[0].toInt() }) { fields ->
                val (left, top, right, bottom) = fields.subList(1, 5).map(String::toInt)
                ComicBlock(fields[5], left, top, right, bottom)
            }
        }
    }

    @Test fun allSixtyBalloonsReachBothReadersWithoutRubyOrMenuText() = runTest {
        for (image in listOf(false, true)) {
            val requested = mutableListOf<Pair<String, String>>()
            val translator = ComicTranslation(true, "auto") { source, texts ->
                texts.map { text ->
                    requested += source to text
                    "번역 $text"
                }
            }
            val pages = pages()
            assertEquals((1..20).toList(), pages.keys.toList())
            for ((page, lines) in pages) {
                val blocks = readComicPage("auto", 1080, 1920, detailed = false, fullPage = image) { lang, zoom ->
                    when {
                        zoom -> emptyList()
                        lang == "ja" -> lines
                        else -> lines.filter { scriptOf(it.text) == lang }
                    }
                }
                assertEquals("Reference page $page", 3, blocks.size)
                assertTrue(blocks.none { it.text == "Menu" || it.text == "えき" || it.text.endsWith("/20") })
                if (page == 1) assertTrue(blocks.single { it.text == "駅前集合" }.hasFurigana)
                if (page == 6) assertTrue(blocks.any { "GO HOME" in it.text })
                var output = emptyList<ComicBlock>()
                val result = translator.run(blocks, progressive = !image) { output = it }
                assertEquals(3, result.displayed)
                assertEquals(blocks.map { "번역 " + it.text }, output.map { it.text })
                if (page == 18) assertEquals(2, output.count { it.text == "번역 Ready?" })
            }
            assertEquals(1, requested.count { it.second == "Ready?" })
            assertEquals(30, requested.count { it.first == "ja" })
            assertEquals(29, requested.count { it.first == "en" })
            assertEquals(59, requested.size)
        }
    }

    @Test fun omittedSmallEnglishBubbleCanBeRecoveredWithoutSendingTheOtherTwoAgain() = runTest {
        val lines = pages().getValue(10)
        val small = lines.single { it.text == "Hello again" }
        val requests = mutableListOf<String>()
        val translator = ComicTranslation(true, "auto") { _, texts ->
            requests += texts
            texts.map { "번역 $it" }
        }
        val first = readComicPage("auto", 1080, 1920, detailed = false) { _, _ -> lines - small }
        assertEquals(2, translator.run(first) { }.displayed)
        requests.clear()
        val region = readComicPage("auto", 200, 90, detailed = true, fullPage = true) { lang, zoom ->
            if (lang != "en" || zoom) emptyList()
            else listOf(small.copy(left = 10, right = 65, top = 30, bottom = 41))
        }
        var recovered = emptyList<ComicBlock>()
        translator.run(region, refresh = true, missingOnly = true) { recovered = it }
        assertEquals(listOf("Hello again"), requests)
        assertEquals("번역 Hello again", recovered.single().text)
    }
}
