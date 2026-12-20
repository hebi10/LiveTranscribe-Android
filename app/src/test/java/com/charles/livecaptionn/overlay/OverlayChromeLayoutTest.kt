package com.charles.livecaptionn.overlay

import com.charles.livecaptionn.service.CaptionPhase
import com.charles.livecaptionn.speech.RecognitionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayChromeLayoutTest {
    @Test fun aCaptureHintReplacesThePhaseAndBacklogWithoutLosingTheLastCaption() {
        val active = OverlayUiState(phase = CaptionPhase.PROCESSING, translating = true,
            messages = listOf(OverlayCaptionMessage(4, "source", "마지막 문장", true)))
        assertEquals("번역 중", overlayStatusLabel(active))
        for ((hint, visible) in listOf("음성 인식이 되지 않습니다" to "음성 인식이 되지 않습니다",
            "연결 복구 중" to "다시 연결 중", "다시 연결 중" to "다시 연결 중")) {
            val ui = active.copy(statusDetail = hint, skippedSpeechSegments = 2)
            assertEquals(visible, overlayStatusLabel(ui))
            assertEquals(visible, bubbleStatusLabel(ui))
            assertEquals("마지막 문장", visibleOverlayMessages(ui).single().translatedText)
        }
    }

    @Test fun pauseAndStopTakePriorityOverStaleRecoveryAndSuggestions() {
        val paused = OverlayUiState(phase = CaptionPhase.PAUSED, status = RecognitionStatus.PAUSED,
            statusDetail = "연결 복구 중", suggestedLanguageCode = "en")
        assertEquals("일시정지됨", overlayStatusLabel(paused))
        assertEquals("일시정지됨", bubbleStatusLabel(paused))
        assertEquals(CaptionPhase.STOPPING.label,
            overlayStatusLabel(paused.copy(phase = CaptionPhase.STOPPING, stopping = true)))
    }

    @Test fun expandedControlsKeepTwoDistinctRowsAcrossNormalWidths() {
        assertEquals(3, overlayActionColumns(324, 6, 1f))
        assertEquals(3, overlayActionColumns(500, 6, 1f))
        assertEquals(3, overlayActionColumns(324, 6, 1.6f))
        assertEquals(3, overlayActionColumns(204, 6, 1f))
    }

    @Test fun minimizedHeaderContainsAccessibleTouchTargets() {
        assertEquals(48, OverlayChromeMetrics.TOUCH_DP)
        assertTrue(OverlayChromeMetrics.MINIMIZED_HEIGHT_DP >=
            OverlayChromeMetrics.TOUCH_DP + 2 * OverlayChromeMetrics.VERTICAL_PADDING_DP)
        assertTrue(OverlayChromeMetrics.LABELED_CONTROL_MIN_WIDTH_DP >= OverlayChromeMetrics.TOUCH_DP)
    }

    @Test fun defaultPopupRetainsCaptionAndResizeWithCompactControls() {
        val chrome = overlayChromeState(OverlayUiState(), followingLatest = true)
        assertTrue(chrome.normalHeader)
        assertTrue(chrome.captionBody)
        assertTrue(chrome.resizeHandle)
        assertFalse(chrome.minimizedHeader)
        assertFalse(chrome.expandedControls)
        assertFalse(chrome.latestAction)
        assertTrue(chrome.stopEnabled)
    }

    @Test fun expandedViewKeepsContentAndOffersReadingRecovery() {
        val chrome = overlayChromeState(OverlayUiState(controlsExpanded = true), followingLatest = false)
        assertTrue(chrome.normalHeader)
        assertTrue(chrome.captionBody)
        assertTrue(chrome.expandedControls)
        assertTrue(chrome.latestAction)
    }

    @Test fun minimizedViewHidesBodyButRetainsCloseAndRestore() {
        val chrome = overlayChromeState(OverlayUiState(controlsExpanded = true, minimized = true), followingLatest = false)
        assertFalse(chrome.normalHeader)
        assertTrue(chrome.minimizedHeader)
        assertFalse(chrome.captionBody)
        assertFalse(chrome.expandedControls)
        assertFalse(chrome.resizeHandle)
        assertFalse(chrome.latestAction)
    }

    @Test fun stoppingBlocksStopWhileRetainingRestoreInteraction() {
        val chrome = overlayChromeState(OverlayUiState(stopping = true, minimized = true), followingLatest = false)
        assertFalse(chrome.stopEnabled)
        assertTrue(chrome.minimizedHeader)
    }

    @Test fun popupDoesNotChangeStoredGeometryOnVisualStateChanges() {
        val preferred = OverlayGeometryPreference(24, 260, 340, 160)
        val geometry = OverlayGeometryState(preferred, 1f)
        val bounds = OverlayBounds(0, 24, 1080, 1800)
        val ui = OverlayUiState(controlsExpanded = true, minimized = true)
        val chrome = overlayChromeState(ui, followingLatest = false)
        assertTrue(chrome.minimizedHeader)
        geometry.display(bounds, 220, 108, minimizedHeight = OverlayChromeMetrics.MINIMIZED_HEIGHT_DP)
        assertEquals(preferred, geometry.preference)
    }
}
