package com.charles.livecaptionn.speech

import com.charles.livecaptionn.cloud.CloudCaptionEvent
import com.charles.livecaptionn.cloud.CloudCaptionTask
import org.junit.Assert.assertEquals
import org.junit.Test

class CloudCaptionBufferTest {
    @Test
    fun streamingTranslationKeepsDecimalAcrossDeltasAndDrainsRemainingLine() {
        var id = 0L
        val final = mutableListOf<Pair<Long, String>>()
        val buffer = CloudCaptionBuffer(CloudCaptionTask.TRANSLATE, { ++id }) { key, text, complete ->
            if (complete) final += key to text
        }

        buffer.delta(CloudCaptionEvent.Delta("값은 3.", null))
        buffer.delta(CloudCaptionEvent.Delta("14입니다. 다음 값", null))
        buffer.finish()
        buffer.finish()

        assertEquals(listOf(1L to "값은 3.14입니다.", 2L to "다음 값"), final)
    }

    @Test
    fun recognitionCompletionReplacesItsOwnDraftAndIgnoresLateDelta() {
        var id = 0L
        val visible = mutableMapOf<Long, String>()
        val buffer = CloudCaptionBuffer(CloudCaptionTask.TRANSCRIBE, { ++id }) { key, text, _ ->
            visible[key] = text
        }

        buffer.delta(CloudCaptionEvent.Delta("Good", "first"))
        buffer.delta(CloudCaptionEvent.Delta("Later", "second"))
        buffer.final(CloudCaptionEvent.Final("Good morning", "first"))
        buffer.delta(CloudCaptionEvent.Delta(" stale", "first"))

        assertEquals(mapOf(1L to "Good morning", 2L to "Later"), visible)
    }
}
