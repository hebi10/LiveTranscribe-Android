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
        assertEquals(64, comicHash(body).length)
        assertNotEquals(comicHash(body), com.charles.livecaptionn.cloud.relayRequestHash(body))
    }

    @Test fun serverHashVector() {
        val bytes = """{"installation":"12345678-1234-4123-8abc-0123456789ab","nonce":"87654321-4321-4321-bcde-9876543210ab","source":"ja","texts":["行こう！","待って。"]}""".encodeToByteArray()
        assertEquals("d62acb446f4d788314da43a8ef895edef38c31854be844b2918881b670ff1f7a", comicHash(bytes))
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
