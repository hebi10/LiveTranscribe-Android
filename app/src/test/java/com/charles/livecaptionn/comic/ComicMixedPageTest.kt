package com.charles.livecaptionn.comic

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ComicMixedPageTest {
    private val ja = ComicBlock("行こう！", 710, 200, 752, 365)
    private val en = ComicBlock("WAIT FOR ME!", 80, 480, 430, 536)
    private val han = ComicBlock("手紙", 300, 720, 355, 829)

    @Test fun zoomedRubyOverridesEarlierChineseGuessOnTheSameBubble() = runTest {
        val calls = mutableListOf<String>()
        val translator = ComicTranslation("auto") { lang, texts ->
            calls += lang
            texts.map { if (lang == "ja") "편지" else "화장지" }
        }
        translator.run(listOf(han)) { }
        var corrected = ""
        translator.run(listOf(han.copy(hasFurigana = true)), refresh = true, missingOnly = true) {
            corrected = it.single().text
        }
        assertEquals(listOf("zh", "ja"), calls)
        assertEquals("편지", corrected)
        translator.run(listOf(han), refresh = true, missingOnly = true) { corrected = it.single().text }
        assertEquals("편지", corrected)
        assertEquals(2, calls.size)
    }

    @Test fun kanjiRetainJapaneseHintButPronunciationIsNeverSent() = runTest {
        val calls = mutableListOf<Pair<String, List<String>>>()
        for (source in listOf("auto", "zh")) {
            val translator = ComicTranslation(source) { lang, texts ->
                calls += lang to texts
                texts.map { "편지" }
            }
            translator.run(listOf(han.copy(hasFurigana = true))) { }
        }
        assertEquals(listOf("ja" to listOf("手紙"), "zh" to listOf("手紙")), calls)
    }

    @Test fun autoRoutesEachBalloonAndPreservesReadingOrderAndRepeatedPositions() = runTest {
        val copy = ja.copy(top = 1050, bottom = 1215)
        val blocks = readComicPage("auto", 1080, 1920, false) { _, _ -> listOf(en, copy, han, ja) }
        assertEquals(listOf(ja, en, han, copy), blocks)
        val calls = mutableListOf<Pair<String, List<String>>>()
        val translate = ComicTranslation("auto") { lang, texts ->
            calls += lang to texts
            texts.map { "번역 $it" }
        }
        val shown = mutableListOf<List<ComicBlock>>()
        translate.run(blocks) { shown += it }
        assertEquals(listOf("ja" to listOf("行こう！", "手紙"), "en" to listOf("WAIT FOR ME!")), calls)
        assertEquals(blocks.map { it.copy(text = "번역 ${it.text}") }, shown.last())
        translate.run(blocks.reversed()) { assertEquals(shown.last().reversed(), it) }
        assertEquals(2, calls.size)
    }

    @Test fun englishDoesNotDisableChineseSpellingCorrectionAndBothPositionsSurvive() = runTest {
        val calls = mutableListOf<String>()
        val zh = han.copy(text = "今天天气很好")
        val blocks = readComicPage("auto", 1080, 1920, false) { language, enlarged ->
            check(!enlarged)
            calls += language
            when (language) {
                "zh" -> listOf(zh)
                "en" -> listOf(en, zh.copy(text = "WRONG"))
                else -> listOf(zh.copy(text = "今天天気很好"), en.copy(text = "WAITFORME!"))
            }
        }
        assertEquals(listOf("ja", "zh", "en"), calls)
        assertEquals(listOf(en, zh), blocks)
    }

    @Test fun mixedPageAcceptsWordSpacingWithoutReplacingKanjiWithLatinGuesses() = runTest {
        val result = readComicPage("auto", 1080, 1920, false) { language, enlarged ->
            check(!enlarged)
            if (language == "en") listOf(ja.copy(text = "NOISE"), en, han.copy(text = "Menu"))
            else listOf(ja, en.copy(text = "WAITFORME!"), han)
        }
        assertEquals(listOf(ja, en, han), result)
    }

    @Test fun aSeparateChineseBalloonCanCorrectItsJapaneseReadingWithoutChangingItsNeighbours() = runTest {
        val wronglyRead = ComicBlock("火車来年！", 380, 710, 590, 762)
        val name = ComicBlock("手紙", 540, 1120, 680, 1170)
        val chinese = wronglyRead.copy(text = "火车来了！")
        val detected = readComicPage("auto", 1080, 1920, detailed = false) { language, zoom ->
            check(!zoom)
            when (language) {
                "ja" -> listOf(en, ja, wronglyRead, name)
                "zh" -> listOf(chinese, name.copy(text = "手纸"), ja.copy(text = "你好吗"))
                else -> listOf(en)
            }
        }
        assertEquals(listOf(ja, en, chinese, name), detected)
        val sent = mutableMapOf<String, List<String>>()
        ComicTranslation("auto") { lang, texts ->
            sent[lang] = texts
            texts.map { "번역" }
        }.run(detected) {}
        assertEquals(listOf(chinese.text), sent["zh"])
        assertEquals(listOf(ja.text, name.text), sent["ja"])
        assertEquals(listOf(en.text), sent["en"])
    }

    @Test fun distinctSimplifiedCharactersBeatTheNextBalloonsKana() {
        for (text in listOf("火车来了！", "在那边！", "我在车站", "门开了")) {
            assertEquals(text, "zh", comicLanguage(text, hasKana = true, previousJapanese = true))
        }
        assertEquals("ja", comicLanguage("東京駅", hasKana = true, previousJapanese = false))
    }

    @Test fun automaticRoutingRetainsAChineseLineAlongsideJapaneseAndEnglish() = runTest {
        val calls = mutableListOf<String>()
        val service = ComicTranslation("auto") { lang, texts ->
            calls += lang
            texts.map { "번역" }
        }
        service.run(listOf(ja, en, han.copy(text = "你好"))) {}
        assertEquals(listOf("ja", "en", "zh"), calls)
    }

    @Test fun aMixedSentenceIsNotSplitAndFullWidthMenusLinksAndKoreanStayLocal() {
        val mixed = en.copy(text = "今 から GO HOME")
        val latin = en.copy(text = "ＷＡＩＴ！", top = 900, bottom = 956)
        val controls = listOf("Ｍｅｎｕ", "Ｓｉｇｎ Ｉｎ", "ＷＷＷ．ＴＥＳＴ．ＣＯＭ", "a ＠ b.org", "한글 AI")
            .mapIndexed { i, s -> en.copy(text = s, top = 1150 + i * 110, bottom = 1206 + i * 110) }
        val result = groupComicText("auto", 1080, 1920, controls + mixed + latin)
        assertEquals(listOf("今から GO HOME", "WAIT！"), result.map { it.text })
        assertEquals("ja", detectComicLanguage(listOf(result.first())))
    }

    @Test fun shortAmbiguousHanFollowsConfirmedJapaneseOnceButNotAcrossSessionsOrClearChinese() = runTest {
        val languages = mutableListOf<String>()
        val service = ComicTranslation("auto") { lang, _ -> languages += lang; listOf("번역") }
        service.run(listOf(ja)) {}
        service.run(listOf(han)) {}
        service.run(listOf(han.copy(text = "你在做什么？"))) {}
        service.run(listOf(han)) {}
        service.clear()
        service.run(listOf(han)) {}
        assertEquals(listOf("ja", "ja", "zh", "zh", "zh"), languages)
    }

    @Test fun zoomRecoversTinySpeechWithoutDuplicatingOrOverwritingCompleteReadings() = runTest {
        val tiny = en.copy(text = "Hello!", bottom = 488)
        val calls = mutableListOf<Boolean>()
        val stats = ComicReadStats()
        val page = readComicPage("auto", 1080, 1920, false, stats) { _, zoom ->
            calls += zoom
            if (zoom) listOf(tiny, ja, han.copy(text = "手紙です")) else listOf(tiny, ja, han)
        }
        assertEquals(listOf(ja, tiny, han.copy(text = "手紙です")), page)
        assertEquals(1, calls.count { it })
        assertEquals(3, stats.balloons)
        assertTrue(stats.small > 0)
        assertFalse(stats.toString().contains("Hello"))
    }

    @Test fun largeSingleKanjiAndUnevenFragmentsSurviveWithoutLiftingNoiseLimits() {
        val big = ComicBlock("敵", 400, 250, 560, 410)
        val right = ComicBlock("来", 120, 718, 258, 854)
        val tail = ComicBlock("た", 266, 755, 320, 810)
        val noise = listOf(big.copy(text = "！"), ComicBlock("山", 470, 1111, 474, 1115))
        assertEquals(listOf("敵", "来た"), groupComicText("ja", 1080, 1920,
            listOf(big, tail, right) + noise).map { it.text })
        assertTrue(groupComicText("auto", 1080, 1920, noise).isEmpty())
    }

    @Test fun unchangedRepliesLeaveOriginalVisibleAndRetryOnlyMissingPieces() = runTest {
        val calls = mutableListOf<List<String>>()
        val service = ComicTranslation("auto") { _, texts ->
            calls += texts
            texts.map { if (it == "手紙" && calls.size == 1) " 手紙 " else "번역 $it" }
        }
        val shown = mutableListOf<List<ComicBlock>>()
        val first = service.run(listOf(ja, han)) { shown += it }
        assertEquals(1, first.untranslated)
        assertEquals(listOf(ja.copy(text = "번역 行こう！")), shown.single())
        val recovered = service.run(listOf(ja, han), refresh = true, missingOnly = true) { shown += it }
        assertEquals(0, recovered.untranslated)
        assertEquals(listOf(listOf("行こう！", "手紙"), listOf("手紙")), calls)
        assertEquals(listOf("번역 行こう！", "번역 手紙"), shown.last().map { it.text })
    }

    @Test fun unchangedEnglishAndPunctuationOnlyChangesNeverEnterCache() = runTest {
        var requests = 0
        val service = ComicTranslation("auto") { _, _ ->
            if (++requests == 1) listOf("wait for me.") else listOf("기다려!")
        }
        service.run(listOf(en)) { fail("Do not obscure original") }
        service.run(listOf(en)) { assertEquals("기다려!", it.single().text) }
        assertEquals(2, requests)
    }

    @Test fun nonKoreanParaphraseNeverCoversTheArtAndOnlyThatReplyIsRetried() = runTest {
        val calls = mutableListOf<List<String>>()
        val service = ComicTranslation("auto") { _, texts ->
            calls += texts
            texts.map { if (it != "WAIT!") "가자!" else if (calls.size == 1) "Please wait." else "기다려!" }
        }
        val page = listOf(en.copy(text = "GO!"), en.copy(text = "WAIT!"))
        var shown = emptyList<ComicBlock>()
        val result = service.run(page) { shown = it }
        assertEquals(1, result.untranslated)
        assertEquals(1, result.nonKorean)
        assertEquals(listOf("가자!"), shown.map { it.text })
        service.run(page, refresh = true, missingOnly = true) { shown = it }
        assertEquals(listOf("WAIT!"), calls.last())
        assertEquals(listOf("가자!", "기다려!"), shown.map { it.text })
    }

    @Test fun unambiguousNamesAcronymsAndNumbersRemainVisibleWithoutCountingAsFailures() = runTest {
        val service = ComicTranslation("auto") { _, texts -> texts }
        val retained = listOf("Dr. Brown", "NASA", "007", "U.S.A.").map { en.copy(text = it) }
        val page = retained + listOf("WAIT", "GO", "NO").map { en.copy(text = it) }
        val result = service.run(page) { fail("Do not obscure the original") }
        assertEquals(3, result.untranslated)
        assertEquals(0, result.nonKorean)
        assertEquals(4, result.retained)
        val cached = service.run(retained) { fail() }
        assertEquals(0, cached.requested)
        assertEquals(0, cached.untranslated)
        assertEquals(4, cached.retained)
    }

    @Test fun aRegionRetryReusesTheDisplayedJapaneseWordEvenIfItsKanaHintWasCroppedOut() = runTest {
        val calls = mutableListOf<String>()
        val service = ComicTranslation("auto") { language, texts ->
            calls += language
            texts.map { if (language == "ja") "편지" else "화장지" }
        }
        service.run(listOf(ja, han)) {}
        val crop = listOf(han.copy(left = han.left + 1))
        val result = service.run(crop, refresh = true, missingOnly = true) {
            assertEquals(listOf(crop.single().copy(text = "편지")), it)
        }
        assertEquals(0, result.requested)
        assertEquals(listOf("ja"), calls)
    }

    @Test fun cancelledOrRejectedSecondLanguageKeepsTheCompletedFirstOne() = runTest {
        val calls = mutableListOf<String>()
        val service = ComicTranslation("auto") { lang, _ ->
            calls += lang
            if (calls.size == 2) throw java.io.IOException()
            listOf("번역")
        }
        val shown = mutableListOf<Int>()
        assertTrue(runCatching { service.run(listOf(ja, en)) { shown += it.size } }.isFailure)
        service.run(listOf(ja, en), refresh = true, missingOnly = true) { shown += it.size }
        assertEquals(listOf("ja", "en", "en"), calls)
        assertEquals(listOf(1, 2), shown)
    }
}
