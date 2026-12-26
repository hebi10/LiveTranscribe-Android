package com.charles.livecaptionn.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicTextGroupingTest {
    @Test fun automaticPagesKeepVerticalJapaneseChineseAndEnglishWordBoundaries() {
        val samples = listOf(
            listOf(ComicBlock("行こう！", 490, 200, 519, 316),
                ComicBlock("一緒に", 530, 200, 560, 290)) to "一緒に行こう！",
            listOf(ComicBlock("早", 70, 530, 102, 562),
                ComicBlock("安", 109, 530, 141, 562)) to "早安",
            listOf(ComicBlock("Hello", 70, 209, 165, 246),
                ComicBlock("world!", 172, 210, 301, 247)) to "Hello world!"
        )
        val noise = listOf(ComicBlock("Settings", 250, 504, 388, 535),
            ComicBlock("내 번역 ABC", 144, 405, 308, 440), ComicBlock("メニュー", 230, 724, 363, 760))
        for ((lines, expected) in samples) {
            assertEquals(listOf(expected), groupComicText("auto", 720, 1600, noise + lines).map { it.text })
        }
    }

    @Test fun detailedReadCombinesByPositionKeepingIdenticalSpeechAtDifferentPositions() {
        val normal = listOf(ComicBlock("行こう！", 490, 200, 519, 316),
            ComicBlock("行こう！", 40, 410, 69, 526))
        val small = ComicBlock("え？", 200, 350, 214, 377)
        val zoom = listOf(ComicBlock("行こぅ！", 492, 202, 518, 316), small, small.copy(top = 351))
        assertEquals(listOf(normal[0], small, normal[1]), mergeComicReadings(normal, zoom))
    }

    @Test fun aSuccessfulReplacementKeepsEarlierUnmatchedBubbles() {
        val first = ComicBlock("기다려", 160, 170, 270, 204)
        val second = ComicBlock("그만!", 520, 290, 632, 324)
        val refreshed = first.copy(text = "잠깐!", top = 172)
        assertEquals(listOf(refreshed, second), mergeComicReadings(listOf(refreshed), listOf(first, second)))
    }

    @Test fun detailedReadRestoresAMissingLineInsideAnExistingBubbleWithoutAddingMenus() {
        val first = ComicBlock("I heard", 110, 300, 215, 327)
        val zoom = listOf(
            first.copy(text = "I heord", top = 301),
            ComicBlock("a voice.", 112, 335, 216, 360),
            ComicBlock("Menu", 90, 410, 159, 439),
            ComicBlock("1/12", 90, 1430, 159, 1450),
        )
        assertEquals(listOf(ComicBlock("I heard a voice.", 110, 300, 216, 360)),
            groupComicText("en", 720, 1600, listOf(first), zoom))
    }

    @Test fun bottomControlStripAndPartialCaptionAtTopAreNotDialogue() {
        val lines = listOf(
            ComicBlock("着くよ", 792, 11, 838, 206),
            ComicBlock("タブ0ドラッグ0拡大0", 220, 1710, 870, 1758),
            ComicBlock("急いで！", 209, 710, 245, 868)
        )
        assertEquals(listOf(lines.last()), groupComicText("ja", 1080, 1920, lines))
    }

    @Test fun fragmentedJapaneseRunsDownEachColumnThenRightToLeft() {
        val lines = listOf(
            ComicBlock("行こう！", 490, 200, 519, 316),
            ComicBlock("に", 532, 261, 560, 290),
            ComicBlock("一 緒", 530, 200, 560, 258),
            ComicBlock("待", 176, 225, 208, 257),
            ComicBlock("って！", 175, 262, 205, 348)
        )

        assertEquals(listOf(
            ComicBlock("一緒に行こう！", 490, 200, 560, 316),
            ComicBlock("待って！", 175, 225, 208, 348)
        ), groupComicText("ja", 720, 1600, lines))
    }

    @Test fun finalSingleCharacterColumnBelongsToTheVerticalBalloon() {
        val lines = listOf(
            ComicBlock("う", 352, 214, 384, 246),
            ComicBlock("今すぐ帰ろ", 396, 210, 428, 369),
            ComicBlock("早", 70, 530, 102, 562),
            ComicBlock("安", 109, 530, 141, 562)
        )

        assertEquals(listOf(
            ComicBlock("今すぐ帰ろう", 352, 210, 428, 369),
            ComicBlock("早安", 70, 530, 141, 562)
        ), groupComicText("ja", 720, 1600, lines))
    }

    @Test fun detachedPunctuationRestoresQuestionsOnlyWithAdjacentDialogue() {
        val lines = listOf(
            ComicBlock("？", 504, 279, 533, 309),
            ComicBlock("何で", 505, 208, 536, 272),
            ComicBlock("！", 410, 720, 442, 752)
        )

        assertEquals(listOf(ComicBlock("何で？", 504, 208, 536, 309)),
            groupComicText("ja", 720, 1600, lines))
    }

    @Test fun horizontalFragmentsAndLinesJoinWithoutCrossingTheOtherBalloon() {
        val lines = listOf(
            ComicBlock(" World! ", 172, 210, 301, 247),
            ComicBlock("Still there?", 413, 213, 610, 249),
            ComicBlock("Hello", 70, 209, 165, 246),
            ComicBlock(" How  are\tyou? ", 68, 262, 294, 298)
        )

        assertEquals(listOf(
            ComicBlock("Hello World! How are you?", 68, 209, 301, 298),
            ComicBlock("Still there?", 413, 213, 610, 249)
        ), groupComicText("en", 720, 1600, lines))
    }

    @Test fun overlappingRecognitionIsDeduplicatedOnlyWhereItOccurs() {
        val lines = listOf(
            ComicBlock("再见", 650, 202, 712, 230),
            ComicBlock("再 见！", 650, 200, 733, 231),
            ComicBlock("再见！", 649, 201, 731, 231),
            ComicBlock("再见！", -6, 500, 82, 530),
            ComicBlock("再见！", 725, 660, 810, 690)
        )

        assertEquals(listOf(
            ComicBlock("再见！", 650, 200, 720, 231),
            ComicBlock("再见！", 0, 500, 82, 530)
        ), groupComicText("zh", 720, 1600, lines))
    }

    @Test fun selectedScriptExcludesKoreanOverlaysStatusChromeAndNoise() {
        val lines = listOf(
            ComicBlock("Carrier", 23, 8, 116, 32),
            ComicBlock("9:41 AM", 228, 200, 348, 230),
            ComicBlock("5G 92%", 276, 302, 388, 330),
            ComicBlock("내 번역 ABC", 144, 405, 308, 440),
            ComicBlock("Settings", 250, 504, 388, 535),
            ComicBlock("下一章", 260, 610, 370, 642),
            ComicBlock("メニュー", 230, 724, 363, 760),
            ComicBlock("www.example.com", 100, 845, 297, 875),
            ComicBlock("!! ...", 328, 935, 396, 965),
            ComicBlock("x", 400, 1005, 418, 1032),
            ComicBlock("訳", 53, 1091, 57, 1096),
            ComicBlock("Home", 282, 1565, 363, 1592)
        )

        for (language in listOf("auto", "en", "zh", "ja")) {
            assertTrue(language, groupComicText(language, 720, 1600, lines).isEmpty())
        }
    }

    @Test fun filtersAccountControlsAndSanitizesBeforeBuildingARequest() {
        val lines = listOf(
            ComicBlock("Sign In", 85, 140, 220, 171),
            ComicBlock("user@site.example", 85, 240, 320, 271),
            ComicBlock("H\u200bello\u0000!", 85, 340, 220, 371)
        )

        assertEquals(listOf("Hello!"), groupComicText("en", 720, 1600, lines).map { it.text })
    }

    @Test fun keepsShortReactionsInTheChosenLanguage() {
        val lines = listOf(
            ComicBlock("え？", 60, 160, 112, 188),
            ComicBlock("Go!", 135, 400, 210, 437),
            ComicBlock("你好", 335, 750, 398, 780)
        )

        assertEquals(listOf("え？", "你好"), groupComicText("ja", 720, 1600, lines).map { it.text })
        assertEquals(listOf("Go!"), groupComicText("en", 720, 1600, lines).map { it.text })
        assertEquals(listOf("你好"), groupComicText("zh", 720, 1600, lines).map { it.text })
    }

    @Test fun pageKeepsEveryPositionEvenBeyondOneRequestOrOneOcrWindow() {
        val lines = (0..199).map { i ->
            val y = 100 + (i / 5) * 32
            val x = 20 + (i % 5) * 140
            ComicBlock("Hello there", x, y, x + 90, y + 14)
        }
        assertEquals(lines, groupComicText("en", 720, 1600, lines))
    }

    @Test fun longParagraphDoesNotTurnAReadablePageIntoAnEmptyOne() {
        val sentence = "It is almost time to go home. ".repeat(4).trim()
        val lines = listOf(
            ComicBlock(sentence, 30, 100, 660, 140),
            ComicBlock(sentence, 30, 146, 660, 186)
        )
        val paragraph = ComicBlock("$sentence $sentence", 30, 100, 660, 186)
        assertEquals(listOf(paragraph), groupComicText("en", 720, 1600, lines))
        assertEquals(listOf(paragraph), groupComicText("en", 720, 1600, listOf(paragraph)))
    }

    @Test fun bottomDialogueContainingRoomOrSeatNumbersIsKept() {
        val line = ComicBlock("Move to A1 then B2", 180, 1710, 385, 1758)
        assertEquals(listOf(line), groupComicText("en", 1080, 1920, listOf(line)))
    }

    @Test fun wideDialogueNearBottomIsNotAReaderControl() {
        val bottom = ComicBlock("もうすぐ着くから待ってね！", 110, 1710, 900, 1758)
        assertEquals(listOf(bottom), groupComicText("ja", 1080, 1920, listOf(bottom)))
    }
}
