package com.charles.livecaptionn.comic

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicPageReaderTest {
    @Test fun fivePixelDialogueAcceptedOnEnlargementAlsoSurvivesAnAutomaticTinyCrop() = runTest {
        val word = ComicBlock("Wait here", 22, 64, 56, 69)
        val speck = ComicBlock("Noise", 23, 90, 39, 94)
        val menu = ComicBlock("Menu", 20, 10, 41, 17)
        val result = readComicPage("auto", 144, 114, detailed = false, fullPage = true) { language, zoom ->
            if (!zoom) emptyList() else when (language) {
                "ja" -> listOf(word.copy(text = "Waithere"), speck, menu)
                "en" -> listOf(word, speck, menu)
                else -> emptyList()
            }
        }
        assertEquals(listOf(word), result)
    }

    @Test fun automaticTinyCropCanReadKanaOnTheFirstEnlargedPass() = runTest {
        val text = ComicBlock("またね", 62, 66, 111, 81)
        val calls = mutableListOf<Pair<String, Boolean>>()
        val result = readComicPage("auto", 176, 144, detailed = false, fullPage = true) { language, zoom ->
            calls += language to zoom
            if (language == "ja" && zoom) listOf(text) else emptyList()
        }
        assertEquals(listOf(text), result)
        assertEquals(listOf("ja" to true), calls)
    }

    @Test fun tinyCropCorrectsChineseWithoutLoadingAnUnrelatedModel() = runTest {
        val text = ComicBlock("没关系", 64, 64, 148, 92)
        val calls = mutableListOf<Pair<String, Boolean>>()
        val result = readComicPage("auto", 212, 156, detailed = false, fullPage = true) { language, zoom ->
            calls += language to zoom
            when (language) {
                "ja" -> listOf(text.copy(text = "没関系"))
                "zh" -> listOf(text)
                else -> emptyList()
            }
        }
        assertEquals(listOf(text), result)
        assertEquals(listOf("ja" to true, "zh" to true), calls)
    }

    @Test fun tinyRegionRespectsTheChosenModelAndCanFallBackToOriginalPixels() = runTest {
        val text = ComicBlock("Hello!", 63, 64, 138, 91)
        val calls = mutableListOf<Pair<String, Boolean>>()
        val result = readComicPage("en", 202, 155, detailed = false, fullPage = true) { language, zoom ->
            calls += language to zoom
            if (zoom) emptyList() else listOf(text)
        }
        assertEquals(listOf(text), result)
        assertEquals(listOf("en" to true, "en" to false), calls)
    }

    @Test fun aShiftedLatinGuessOnTopOfKanaNeverReachesTheTranslator() = runTest {
        val kana = ComicBlock("またね", 493, 1237, 571, 1261)
        val repeat = kana.copy(top = 1546, bottom = 1570)
        val english = ComicBlock("Wait!", 620, 1236, 698, 1260)
        for (guess in listOf(ComicBlock("tta", 516, 1234, 579, 1263), ComicBlock("ABC", 480, 1243, 574, 1267))) {
            val result = readComicPage("auto", 1080, 1920, detailed = true) { language, _ ->
                if (language == "en") listOf(guess, english) else listOf(kana, repeat)
            }
            assertEquals(listOf(english, kana, repeat), result)
        }
    }

    @Test fun enlargedCropRejectsTheSameLatinGuessButPreservesNewSpeech() = runTest {
        val kana = ComicBlock("またね", 493, 1237, 571, 1261)
        val guess = ComicBlock("tta", 516, 1234, 579, 1263)
        val other = guess.copy(top = 1534, bottom = 1563)
        val crop = listOf(guess, other)
        for (manual in listOf(false, true)) {
            val result = readComicPage("auto", 1080, 1920, detailed = manual,
                recoverSmall = { _, _, _ -> crop }) { language, enlarged ->
                when {
                    enlarged -> crop
                    language == "ja" -> listOf(kana)
                    else -> emptyList()
                }
            }
            assertEquals(listOf(kana, other), result)
        }
    }

    private val bubble = ComicBlock("行こう！", 490, 200, 519, 316)

    @Test fun aManualRereadCannotReplaceAKanjiNameWithTheChineseModelWhenRubyIdentifiedIt() = runTest {
        val base = ComicBlock("東京", 60, 25, 140, 65)
        val ruby = ComicBlock("とうきょう", 61, 5, 139, 22)
        val result = readComicPage("auto", 720, 1600, detailed = true, fullPage = true) { language, zoom ->
            when {
                zoom -> listOf(ruby)
                language == "ja" -> listOf(base, ruby)
                language == "zh" -> listOf(base.copy(text = "东京"))
                else -> emptyList()
            }
        }
        assertEquals(listOf(base.copy(hasFurigana = true)), result)
    }

    @Test fun aSpecialistFragmentCannotDropNegationOrChangeANumber() = runTest {
        for ((whole, fragment) in listOf(
            "Do not go!" to "go!",
            "Do not go!" to "Do go now!",
            "Take room 120" to "Take room 12",
            "Take room 120" to "Take room 128",
            "Wait 1.5 hours" to "Wait 15 hours",
            "不能走" to "现在走",
        )) {
            val line = ComicBlock(whole, 100, 300, 280, 330)
            val result = readComicPage("auto", 720, 1600, false) { language, zoom ->
                check(!zoom)
                if (language == "ja") listOf(line)
                else listOf(line.copy(text = fragment, left = if (fragment == "go!") 230 else 100))
            }
            assertEquals(whole, listOf(line), result)
        }
    }

    @Test fun manualRetryFindsEnglishMissedOnAJapanesePage() = runTest {
        val missed = ComicBlock("Wait!", 30, 420, 90, 440)
        val result = readComicPage("auto", 720, 1600, detailed = true) { language, zoom ->
            when {
                zoom -> emptyList()
                language == "en" -> listOf(missed, bubble.copy(text = "Noise"))
                else -> listOf(bubble)
            }
        }
        assertEquals(listOf(bubble, missed), result)
    }

    @Test fun manualRetryStillChecksForEnglishAfterTheChineseModelFindsDialogue() = runTest {
        val chinese = bubble.copy(text = "你好")
        val english = ComicBlock("Wait!", 30, 420, 90, 440)
        val result = readComicPage("auto", 720, 1600, true) { language, zoom ->
            when {
                zoom -> emptyList()
                language == "zh" -> listOf(chinese)
                language == "en" -> listOf(english)
                else -> emptyList()
            }
        }
        assertEquals(listOf(chinese, english), result)
    }

    @Test fun manualRetryNeverOverridesAnExplicitLanguage() = runTest {
        val result = readComicPage("ja", 720, 1600, true) { language, _ ->
            check(language == "ja")
            listOf(bubble)
        }
        assertEquals(listOf(bubble), result)
    }

    @Test fun selectedImageRetryRecoversChineseWhenOnlyEnglishWasVisibleInitially() = runTest {
        val english = ComicBlock("Wait!", 30, 420, 90, 440)
        val chinese = ComicBlock("不要走", 300, 0, 410, 30)
        val result = readComicPage("auto", 720, 1600, true, fullPage = true) { language, zoom ->
            when {
                zoom -> emptyList()
                language == "zh" -> listOf(chinese)
                else -> listOf(english)
            }
        }
        assertEquals(listOf(chinese, english), result)
    }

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
