package com.charles.livecaptionn.cloud

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** Uses an isolated record and generated test input. Never sends a request or removes an app key. */
@RunWith(AndroidJUnit4::class)
class PersonalCredentialDeviceTest {
    @get:Rule val directory = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    @Test fun reopenEncryptedTestRecordAndPrepareBothDirectRequests() {
        val store = OpenAiApiKeyStore(directory.root)
        val sample = "s" + "k-" + java.util.UUID.randomUUID()
        assertTrue(store.savePersonalCredential(sample))
        val bytes = directory.root.listFiles()!!.single().readBytes()
        assertFalse(bytes.decodeToString().contains(sample))
        assertFalse(store.savePersonalCredential("invalid"))
        val reopened = OpenAiApiKeyStore(directory.root)
        assertTrue(reopened.hasStoredKey())
        val value = requireNotNull(reopened.personalCredential())
        assertTrue(value == sample)
        for (task in CloudCaptionTask.entries) {
            val request = personalStreamRequest(task, value)
            assertEquals("api.openai.com", request.url.host)
            assertNull(request.header("X-Play-Integrity"))
            assertTrue(request.header("Authorization") == "Bearer $sample")
        }
        val page = personalComicRequest("ja", listOf("こんにちは"), value)
        assertEquals("api.openai.com", page.url.host)
        assertNull(page.header("X-Play-Integrity"))
    }

    @Test fun missingRecordFailsLocallyBeforeAnyConnection() = runBlocking {
        val failure = CompletableDeferred<String>()
        val provider = PersonalOpenAiTransport(OpenAiApiKeyStore(directory.root))
        val socket = provider.connect(CloudCaptionTask.TRANSLATE, object : OpenAiSocketListener {
            override fun onOpen() { failure.complete("unexpected connection") }
            override fun onMessage(text: String) { failure.complete("unexpected response") }
            override fun onDisconnected(code: String) { failure.complete(code) }
        })
        try {
            assertEquals("personal_key", withTimeout(5000) { failure.await() })
        } finally {
            socket.cancel()
        }
    }
}
