package com.charles.livecaptionn.comic

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicParenthesesTest {
    private val line = ComicBlock("火车来了！", 220, 420, 540, 486)

    @Test fun removesOnlyStrayOuterMarksAfterGroupingTheBubble() {
        fun read(vararg blocks: ComicBlock) =
            groupComicText("auto", 1080, 1920, blocks.toList()).map { it.text }

        for (text in listOf("(火车来了！", "（ 火车来了！", "火车来了！）", "火车来了！)")) {
            assertEquals(text, listOf(line.text), read(line.copy(text = text)))
        }
        for (text in listOf("(火车来了！)", "（火车来了！）", "（火车来了！)", "(小声)火车来了！",
            "火车(快车)来了！", "「快走！」", "Wait (really?)", "Hi :)")) {
            assertEquals(text, listOf(text), read(line.copy(text = text)))
        }
        assertEquals(listOf("(火车来了！)"), read(
            line.copy(text = "(火车"), line.copy(text = "来了！)", top = 498, bottom = 564)
        ))
        assertEquals(emptyList<String>(), read(line.copy(text = "(MENU")))
    }

    @Test fun removesAnUnmatchedTranslationMarkOnFirstDisplayAndCacheHit() = runTest {
        val translator = ComicTranslation("zh") { _, _ -> listOf("(기차가 왔어!") }
        repeat(2) { read ->
            var shown = emptyList<ComicBlock>()
            val result = translator.run(listOf(line)) { shown = it }
            assertEquals(1 - read, result.requested)
            assertEquals(listOf(line.copy(text = "기차가 왔어!")), shown)
        }
    }

    @Test fun aSpecialistRereadCannotLoseTheOpeningMarkInAVerticalAside() = runTest {
        val aside = ComicBlock("(秘密)", 300, 150, 350, 360)
        val action = ComicBlock("行くよ！", 228, 150, 278, 360)
        val page = readComicPage("auto", 600, 1000, detailed = true) { language, zoom ->
            when {
                zoom -> emptyList()
                language == "ja" -> listOf(aside, action)
                language == "zh" -> listOf(aside.copy(text = "二秘密)"))
                else -> emptyList()
            }
        }
        assertEquals(listOf("(秘密)行くよ！"), page.map { it.text })
    }

    @Test fun bracketsSpanningTranslationChunksArePreserved() = runTest {
        var seen = ""
        ComicTranslation("zh") { _, texts ->
            assertEquals(2, texts.size)
            listOf("（기차가", "왔어!）")
        }.run(listOf(line.copy(text = "火".repeat(181))), progressive = false) {
            seen = it.single().text
        }
        assertEquals("（기차가 왔어!）", seen)
    }
}
