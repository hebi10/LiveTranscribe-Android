package com.charles.livecaptionn.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicTextGroupingTest {
    @Test fun mixedOcrLineDropsOnlyRubySymbolsAndKeepsTheNameAndFollowingKana() {
        val line = ComicBlock("東とう京きょうへ", 200, 281, 320, 340)
        val parts = listOf(
            ComicBlock("東", 200, 300, 240, 340),
            ComicBlock("と", 200, 281, 216, 297),
            ComicBlock("う", 216, 281, 232, 297),
            ComicBlock("京", 240, 300, 280, 340),
            ComicBlock("き", 232, 281, 248, 297),
            ComicBlock("ょ", 248, 281, 264, 297),
            ComicBlock("う", 264, 281, 280, 297),
            ComicBlock("へ", 280, 300, 320, 340),
        )
        assertEquals(line.copy(text = "東京へ", hasFurigana = true), line.withoutInlineFurigana(parts))
        assertEquals(line, line.withoutInlineFurigana(parts.dropLast(1)))
        assertEquals(line, line.withoutInlineFurigana(emptyList()))
    }

    @Test fun sameLineElementBoxesPreserveNormalKanaUnderTheKanji() {
        val line = ComicBlock("食たべる", 300, 150, 360, 270)
        val parts = listOf(
            ComicBlock("食", 300, 150, 340, 190),
            ComicBlock("た", 343, 160, 360, 177),
            ComicBlock("べる", 300, 190, 340, 270),
        )
        assertEquals(line.copy(text = "食べる", hasFurigana = true), line.withoutInlineFurigana(parts))
        val normal = line.copy(text = "食べる")
        assertEquals(normal, normal.withoutInlineFurigana(listOf(parts.first(), parts.last())))
    }

    @Test fun removesOnlySmallKanaRightOfVerticalKanjiOrAboveHorizontalKanji() {
        val name = ComicBlock("山田", 330, 260, 370, 340)
        val reading = ComicBlock("やまだ", 373, 271, 390, 328)
        val city = ComicBlock("東京", 90, 550, 170, 590)
        val pronunciation = ComicBlock("とうきょう", 94, 532, 166, 547)
        for (mode in listOf("auto", "ja")) {
            for (file in listOf(false, true)) {
                val result = groupComicText(mode, 720, 1600,
                    listOf(reading, pronunciation, city, name), fullPage = file)
                assertEquals(listOf(name.copy(hasFurigana = true), city.copy(hasFurigana = true)), result)
                assertEquals("ja", detectComicLanguage(result))
            }
        }
    }

    @Test fun separateDialogueAndOkuriganaAreKeptWhenGeometryIsAmbiguous() {
        val body = ComicBlock("食べる", 300, 300, 420, 340)
        val aboveKana = ComicBlock("そう", 361, 280, 398, 297)
        val offToLeft = ComicBlock("はい", 220, 279, 258, 296)
        val farAbove = ComicBlock("みて", 301, 236, 335, 252)
        val exclamation = ComicBlock("えっ！", 301, 280, 338, 297)
        val chinese = ComicBlock("你好", 300, 700, 380, 740)
        val noise = ComicBlock("はい", 319, 679, 354, 697)
        for (line in listOf(aboveKana, offToLeft, farAbove, exclamation)) {
            assertEquals(listOf(line, body), groupComicText("auto", 720, 1600, listOf(body, line)))
        }
        assertEquals(listOf(noise, chinese), groupComicText("auto", 720, 1600, listOf(chinese, noise)))
        assertEquals(listOf(chinese), groupComicText("zh", 720, 1600, listOf(chinese, noise)))
    }

    @Test fun anEnlargedReadingCanIdentifyTheBaseWithoutBecomingDialogue() {
        val name = ComicBlock("鈴木", 330, 260, 362, 324)
        val reading = ComicBlock("すずき", 365, 271, 373, 310)
        val result = groupComicText("auto", 1080, 1920, listOf(name), listOf(reading), enlarged = true)
        assertEquals(listOf(name.copy(hasFurigana = true)), result)
        val inline = name.copy(hasFurigana = true, left = name.left + 1)
        assertEquals(listOf(name.copy(hasFurigana = true)), mergeComicReadings(
            listOf(name), listOf(inline), preferComplete = true))
    }

    @Test fun oneDetachedKanaNeedsStrongSizeAndAlignmentEvidence() {
        val verb = ComicBlock("来た", 120, 718, 320, 854)
        val kanji = ComicBlock("来", 120, 718, 258, 854)
        val ending = ComicBlock("た", 266, 755, 320, 810)
        assertEquals(verb, verb.withoutInlineFurigana(listOf(kanji, ending)))
        assertEquals("来た", groupComicText("auto", 1080, 1920, listOf(kanji, ending)).single().text)
        val body = ComicBlock("食べる", 300, 300, 420, 340)
        val ruby = ComicBlock("た", 312, 280, 328, 296)
        val reaction = ComicBlock("え", 335, 280, 351, 296)
        assertEquals(listOf(body.copy(hasFurigana = true)),
            groupComicText("auto", 720, 1600, listOf(body, ruby)))
        assertEquals(listOf(reaction, body), groupComicText("auto", 720, 1600, listOf(body, reaction)))
    }

    @Test fun readingDirectionOnlyReordersBalloonsInTheSameRow() {
        val topLeft = ComicBlock("Wait!", 60, 130, 180, 180)
        val topRight = ComicBlock("行こう！", 500, 100, 540, 350)
        val bottomLeft = ComicBlock("Wait!", 60, 250, 180, 300)
        val bottomRight = ComicBlock("Again", 300, 260, 400, 310)
        val page = listOf(bottomLeft, topLeft, bottomRight, topRight)
        assertEquals(listOf(topRight, topLeft, bottomRight, bottomLeft), page.comicReadingOrder(true))
        assertEquals(listOf(topLeft, topRight, bottomLeft, bottomRight), page.comicReadingOrder(false))
        assertEquals(listOf(bottomLeft, topLeft, bottomRight, topRight), page)
        assertTrue(emptyList<ComicBlock>().comicReadingOrder(true).isEmpty())
    }

    @Test fun imageDialogueCanEndWithHomeButChromeAndPrivateTextStayExcluded() {
        val go = ComicBlock("GO", 100, 300, 140, 330)
        val home = ComicBlock("HOME", 145, 300, 230, 330)
        val controls = listOf("HOME", "Menu", "Sign In", "user@mail.org", "www.example.com", "한글 AI")
            .mapIndexed { i, text -> ComicBlock(text, 100, 450 + i * 90, 250, 480 + i * 90) }
        for (language in listOf("en", "auto")) {
            val lines = controls + go + home
            assertEquals(listOf(go.copy(text = "GO HOME", right = 230)),
                groupComicText(language, 720, 1600, lines, fullPage = true))
            assertEquals(listOf(go), groupComicText(language, 720, 1600, lines))
        }
    }

    @Test fun zoomDoesNotChangeANumberByAppendingDigits() {
        val line = ComicBlock("Room 12", 100, 300, 280, 330)
        val zoom = line.copy(text = "Room 120")
        assertEquals(listOf(line), groupComicText("en", 720, 1600, listOf(line), listOf(zoom), enlarged = true))
    }

    @Test fun imageWordSpacingAccountsForTheLatinOcrSideBearings() {
        // The recognizer adds a third of the height on each side of both words.
        val go = ComicBlock("GO", 90, 300, 150, 330)
        val home = ComicBlock("HOME", 135, 300, 240, 330)
        assertEquals(listOf(go.copy(text = "GO HOME", right = 240)),
            groupComicText("en", 720, 1600, listOf(go, home), fullPage = true))
    }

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
