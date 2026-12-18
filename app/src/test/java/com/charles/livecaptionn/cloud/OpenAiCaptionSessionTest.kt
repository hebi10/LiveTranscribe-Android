package com.charles.livecaptionn.cloud

import org.junit.Assert.*
import org.junit.Test

class OpenAiCaptionSessionTest {
    @Test fun abortBeforeTicketRejectsAllAudioAndLateCredentials() {
        val gate = kotlinx.coroutines.CompletableDeferred<String?>()
        val session = RelaySession(CloudCaptionTask.TRANSLATE, "auto", { gate.await() },
            RelayTransport()) { fail("Aborted connection emitted a callback") }
        assertFalse(session.offerPcm(byteArrayOf(1, 2)))
        assertTrue(session.start())
        assertFalse(session.start())
        assertFalse(session.offerPcm(byteArrayOf(1, 2)))
        session.abort()
        gate.complete(null)
        assertFalse(session.offerPcm(byteArrayOf(1, 2)))
    }
}
