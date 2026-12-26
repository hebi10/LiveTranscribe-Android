package com.charles.livecaptionn.comic

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicPageReaderTest {
    private val bubble = ComicBlock("行こう！", 490, 200, 519, 316)

    @Test fun clearJapaneseDialogueDoesNotRunEveryOcrModel() = runTest {
        val calls = mutableListOf<Pair<String, Boolean>>()
        val result = readComicPage("auto", 720, 1600, detailed = false) { language, zoom ->
            calls += language to zoom
            listOf(bubble)
        }
        assertEquals(listOf(bubble), result)
        assertEquals(listOf("ja" to false), calls)
    }

    @Test fun specialistRecognitionAndRetryPreserveSmallDialogueAndWordSpacing() = runTest {
        val calls = mutableListOf<Pair<String, Boolean>>()
        val english = bubble.copy(text = "Almost there!", right = 670, bottom = 230)
        val small = ComicBlock("Wait!", 30, 420, 90, 440)
        val result = readComicPage("auto", 720, 1600, detailed = true) { language, zoom ->
            calls += language to zoom
            when {
                language == "en" && zoom -> listOf(small)
                language == "en" -> listOf(english)
                else -> listOf(english.copy(text = "Almostthere!"))
            }
        }
        assertEquals(listOf(english, small), result)
        assertEquals(listOf("ja" to false, "en" to false, "en" to true), calls)
    }

    @Test fun missingOrAmbiguousFirstPassUsesChineseModelBeforeEnlarging() = runTest {
        val chinese = bubble.copy(text = "今天天气很好")
        for (probe in listOf(emptyList(), listOf(chinese.copy(text = "今天天気很好")))) {
            val result = readComicPage("auto", 720, 1600, detailed = false) { language, zoom ->
                check(!zoom)
                if (language == "zh") listOf(chinese) else probe
            }
            assertEquals(listOf(chinese), result)
        }
    }

    @Test fun secondModelCorrectsSpellingWithoutDroppingOtherBubblesFromThisFrame() = runTest {
        val primary = ComicBlock("Almostthere!", 90, 200, 245, 232)
        val corrected = primary.copy(text = "Almost there!", left = 86)
        val other = ComicBlock("Wait!", 110, 480, 185, 510)
        val small = ComicBlock("Go!", 410, 650, 450, 670)
        for (detailed in listOf(false, true)) {
            val result = readComicPage("auto", 720, 1600, detailed) { language, zoom ->
                when {
                    zoom -> listOf(small)
                    language == "ja" -> listOf(primary, other, other.copy(text = "Menu", top = 810, bottom = 840))
                    else -> listOf(corrected)
                }
            }
            assertEquals(if (detailed) listOf(corrected, other, small) else listOf(corrected, other), result)
        }
    }

    @Test fun manualSelectionKeepsOnlyTheChosenModelEvenForAHandfulOfKanji() = runTest {
        val kanji = bubble.copy(text = "手紙")
        val result = readComicPage("ja", 720, 1600, detailed = false) { language, zoom ->
            check(language == "ja" && !zoom)
            listOf(kanji)
        }
        assertEquals(listOf(kanji), result)
    }

    @Test fun emptyPageUsesOnlyOneEnlargedScanAndNeverInventsALanguage() = runTest {
        var enlargements = 0
        val result = readComicPage("auto", 720, 1600, detailed = false) { _, zoom ->
            if (zoom) enlargements++
            listOf(bubble.copy(text = "Menu"))
        }
        assertTrue(result.isEmpty())
        assertEquals(1, enlargements)
    }
}
