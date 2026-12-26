package com.charles.livecaptionn.overlay

import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.speech.RecognitionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionControlsTest {
    private fun state(id: Long, text: String = "최근 자막") = OverlayUiState(
        status = RecognitionStatus.LISTENING,
        messages = listOf(OverlayCaptionMessage(id, "source", text, true))
    )

    @Test fun dismissedSegmentDoesNotReturnWhenCorrectedOrResumed() {
        val presentation = BubbleCaptionPresentationState()
        val current = state(7)
        assertTrue(presentation.reduce(current, 5000, 0).visible)
        presentation.dismiss(7)
        val corrected = state(7, "교정 자막").copy(translating = true)
        assertFalse(presentation.reduce(corrected, 5000, 1).visible)
        presentation.reduce(current.copy(status = RecognitionStatus.PAUSED), 5000, 2)
        val resumed = presentation.reduce(state(7, "마지막 교정"), 3000, 3)
        assertFalse(resumed.visible)
        assertNull(resumed.message)
        assertNull(resumed.expiresAtMs)
        val next = presentation.reduce(state(8), 3000, 4)
        assertEquals(8L, next.message?.id)
        assertEquals(3004L, next.expiresAtMs)
        presentation.clear()
        assertTrue(presentation.reduce(current, 5000, 5).visible)
    }

    @Test fun staleTapNeverHidesANewerCaptionOrExtendsItsDeadline() {
        val presentation = BubbleCaptionPresentationState()
        presentation.reduce(state(3), 8000, 0)
        presentation.reduce(state(4), 8000, 420)
        presentation.dismiss(3)
        val caption = presentation.reduce(state(4), 8000, 470)
        assertEquals(4L, caption.message?.id)
        assertEquals(8420L, caption.expiresAtMs)
    }

    @Test fun reconnectKeepsTheLastCommittedCaptionUntilRecoveryWithoutRevivingDismissedText() {
        val active = state(5).copy(stableCaptions = false)
        val recovering = active.copy(statusDetail = "연결 복구 중", messages = active.messages +
            OverlayCaptionMessage(6, "draft", "번역 중인 문장", false))
        assertEquals(listOf(5L), visibleOverlayMessages(recovering).map { it.id })
        val presentation = BubbleCaptionPresentationState()
        presentation.reduce(active, 3000, 0)
        val preserved = presentation.reduce(recovering, 3000, 4500)
        assertEquals(5L, preserved.message?.id)
        assertNull(preserved.expiresAtMs)
        presentation.dismiss(5)
        assertFalse(presentation.reduce(recovering, 3000, 5000).visible)
        assertEquals(6L, presentation.reduce(state(6), 3000, 5200).message?.id)
    }

    @Test fun popupActionsWrapEvenlyAndKeepTheirTouchTargets() {
        assertEquals(5, overlayActionColumns(324, 5, 1f))
        assertEquals(3, overlayActionColumns(304, 5, 1f))
        assertEquals(3, overlayActionColumns(204, 5, 1f))
        assertEquals(2, overlayActionColumns(204, 4, 1f))
        assertEquals(3, overlayActionColumns(324, 5, 1.6f))
        assertEquals(1, overlayActionColumns(80, 5, 2f))
    }

    @Test fun originalControlOnlyAppliesToOfflineTranslation() {
        val settings = CaptionSettings(processingEngine = CaptionProcessingEngine.OFFLINE)
        assertTrue(settings.supportsPairedOriginal())
        assertFalse(settings.copy(task = CaptionTask.TRANSCRIBE).supportsPairedOriginal())
        assertFalse(settings.copy(processingEngine = CaptionProcessingEngine.OPENAI).supportsPairedOriginal())
    }

    @Test fun minimizedWindowCanReachRightEdgeAndRestoresOriginalSize() {
        val bounds = OverlayBounds(0, 0, 400, 700)
        val geometry = OverlayGeometryState(OverlayGeometry(0, 34, 340, 160))
        geometry.moveTo(160, 640, bounds, 220, 108, minimizedHeight = 56, minimizedWidth = 240)
        assertEquals(OverlayGeometry(160, 640, 240, 56),
            geometry.display(bounds, 220, 108, minimizedHeight = 56, minimizedWidth = 240))
        assertEquals(OverlayGeometry(60, 540, 340, 160), geometry.display(bounds, 220, 108))
        assertEquals(340, geometry.preference.widthDp)
        assertEquals(160, geometry.preference.heightDp)
    }
}
