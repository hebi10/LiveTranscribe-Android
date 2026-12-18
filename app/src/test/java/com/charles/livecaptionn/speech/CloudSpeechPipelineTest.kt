package com.charles.livecaptionn.speech

import com.charles.livecaptionn.cloud.CloudCaptionEvent
import com.charles.livecaptionn.cloud.CloudCaptionSession
import com.charles.livecaptionn.cloud.CloudCaptionTask
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CloudSpeechPipelineTest {
    private class Link(val send: (CloudCaptionEvent) -> Unit) : CloudCaptionSession {
        var aborted = false
        var frames = 0
        override fun start() = true
        override fun offerPcm(bytes: ByteArray, length: Int): Boolean {
            frames++
            return true
        }
        override suspend fun finish(): Boolean {
            send(CloudCaptionEvent.Closed)
            return true
        }
        override fun abort() { aborted = true }
    }

    private val links = mutableListOf<Link>()
    private val messages = mutableListOf<String>()
    private val errors = mutableListOf<String>()
    private var draftsCleared = 0
    private var lineId = 0L
    private val pipeline = CloudSpeechPipeline(
        createSession = { _, _, callback -> Link(callback).also { links += it } },
        task = CloudCaptionTask.TRANSLATE,
        language = "auto",
        nextId = { ++lineId },
        publish = { _, text, _ -> messages += text },
        discardDrafts = { draftsCleared++ },
        onFailure = errors::add
    )

    @Test fun pauseDiscardsPendingAudioAndRejectsOldCallbacksEvenAfterResume() = runTest {
        val first = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        val old = links.single()
        assertFalse(pipeline.offerPcm(ByteArray(2), 2))
        old.send(CloudCaptionEvent.Ready)
        assertTrue(first.await())
        assertTrue(pipeline.offerPcm(ByteArray(2), 2))
        pipeline.pause()
        assertTrue(old.aborted)
        assertEquals(1, draftsCleared)
        assertFalse(pipeline.offerPcm(ByteArray(2), 2))
        assertFalse(pipeline.awaitReady())
        pipeline.resume()
        val second = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        val fresh = links.last()
        assertNotSame(old, fresh)
        fresh.send(CloudCaptionEvent.Ready)
        assertTrue(second.await())
        old.send(CloudCaptionEvent.Delta("이전", null))
        old.send(CloudCaptionEvent.Error("connection"))
        assertTrue(pipeline.offerPcm(ByteArray(2), 2))
        assertEquals(listOf(1, 1), links.map { it.frames })
        assertTrue(messages.isEmpty())
        assertTrue(errors.isEmpty())
        pipeline.endInput()
        pipeline.resume()
        assertFalse(pipeline.offerPcm(ByteArray(2), 2))
        assertTrue(pipeline.finish())
        assertFalse(pipeline.awaitReady())
    }

    @Test fun aDisconnectAfterStopCannotBeCountedAsSuccessfulFinalization() = runTest {
        val ready = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        links.single().send(CloudCaptionEvent.Ready)
        assertTrue(ready.await())
        pipeline.endInput()
        links.single().send(CloudCaptionEvent.Error("connection"))
        assertFalse(pipeline.finish())
        assertTrue(links.single().aborted)
        assertTrue(errors.isEmpty())
        assertTrue(draftsCleared > 0)
    }

    @Test fun onlyResumingRetriesThePreviousHoldAndNeverReplaysAudio() = runTest {
        val initial = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        links.single().send(CloudCaptionEvent.Ready)
        assertTrue(initial.await())
        pipeline.pause()
        pipeline.resume()
        val blocked = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        links.last().send(CloudCaptionEvent.Error("busy"))
        assertFalse(blocked.await())
        assertTrue(errors.isEmpty())
        val retry = async { pipeline.awaitReady() }
        kotlinx.coroutines.delay(500)
        assertEquals(3, links.size)
        links.last().send(CloudCaptionEvent.Ready)
        assertTrue(retry.await())
        assertTrue(messages.isEmpty())
    }

    @Test fun depletedBalanceKeepsTheLastCaptionAndCompletesNormally() = runTest {
        val ready = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        val link = links.single()
        link.send(CloudCaptionEvent.Ready)
        assertTrue(ready.await())
        link.send(CloudCaptionEvent.Caption("1", "last", "마지막", true))
        link.send(CloudCaptionEvent.Balance(0L))
        link.send(CloudCaptionEvent.Error("balance"))
        assertEquals(listOf("마지막"), messages)
        assertEquals(listOf(cloudErrorMessage("balance")), errors)
        assertTrue(pipeline.finish())
        assertFalse(pipeline.offerPcm(ByteArray(2), 2))
    }

    @Test fun finalSnapshotCannotBeReplayedOrReplaced() = runTest {
        val ready = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        links.single().send(CloudCaptionEvent.Ready)
        assertTrue(ready.await())
        val event = CloudCaptionEvent.Caption("1", "hello", "안녕하세요", true)
        links.single().send(event)
        links.single().send(event.copy(text = "중복"))
        assertEquals(listOf("안녕하세요"), messages)
    }

    @Test fun errorsGiveDistinctRecoveryActionsWithoutRawProviderDetailsOrAutoRetry() = runTest {
        val ready = async(start = CoroutineStart.UNDISPATCHED) { pipeline.awaitReady() }
        links.single().send(CloudCaptionEvent.Error("quota"))
        assertFalse(ready.await())
        assertTrue(errors.single().contains("서버"))
        pipeline.resume()
        assertFalse(pipeline.awaitReady())
        assertEquals(1, links.size)
        assertTrue(cloudErrorMessage("upstream").contains("잠시"))
        assertTrue(cloudErrorMessage("connection").contains("네트워크"))
        assertTrue(cloudErrorMessage("auth").contains("로그인"))
        assertFalse(cloudErrorMessage("unknown-provider-detail").contains("unknown-provider-detail"))
    }
}
