package com.charles.livecaptionn.comic

import org.junit.Assert.*
import org.junit.Test

import org.json.JSONObject

class ComicRequestTest {
    private val install = "c5b5327f-f45c-46ef-b91c-2c9fc7e1b56b"
    private val nonce = "dc485c4b-c753-48d8-b99d-02897ac0e0ac"

    @Test fun requestHasOnlyTextLanguageAndBindingIds() {
        val body = comicRequest("ja", listOf("急いで！", "もう着くよ"), install, nonce)
        val json = JSONObject(body.decodeToString())
        assertEquals(setOf("installation", "nonce", "source", "texts"), json.keys().asSequence().toSet())
        assertEquals("急いで！", json.getJSONArray("texts").getString(0))
        assertEquals(install, json.getString("installation"))
        assertEquals(nonce, json.getString("nonce"))
    }

    @Test fun repeatedRequestsHaveDistinctNoncesEvenForTheSamePage() {
        fun page() = JSONObject(comicRequest("ja", listOf("行こう！"), install).decodeToString())
        val first = page()
        val next = page()
        assertEquals(first.getString("installation"), next.getString("installation"))
        assertNotEquals(first.getString("nonce"), next.getString("nonce"))
    }

    @Test fun badShapesAndUnboundedTextAreRejected() {
        for (texts in listOf(emptyList(), listOf(" "), List(13) { "hi" }, listOf("a".repeat(181)),
            List(8) { "a".repeat(160) })) {
            assertThrows(IllegalArgumentException::class.java) { comicRequest("en", texts, install, nonce) }
        }
        assertThrows(IllegalArgumentException::class.java) { comicRequest("ko", listOf("a"), install, nonce) }
        assertThrows(IllegalArgumentException::class.java) { comicRequest("auto", listOf("Hi"), install, nonce) }
    }

    @Test fun translatedBubblesMustBeAnExactOrderedResponse() {
        val ok = """{"translations":["서둘러!","곧 도착해."]}"""
        assertEquals(listOf("서둘러!", "곧 도착해."), readComicReply(ok, 2))
        assertNull(readComicReply(ok, 1))
        for (bad in listOf("no", """{"translations":[null]}""", """{"translations":[" "]}""",
            """{"translations":["한글"],"extra":1}""", """{"translations":["${"가".repeat(361)}"]}"""))
            assertNull(readComicReply(bad, 1))
    }
}
