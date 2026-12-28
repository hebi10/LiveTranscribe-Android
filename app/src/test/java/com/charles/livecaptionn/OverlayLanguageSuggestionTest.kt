package com.charles.livecaptionn

import com.charles.livecaptionn.overlay.*
import com.charles.livecaptionn.service.CaptionPhase
import org.junit.Assert.*
import org.junit.Test

class OverlayLanguageSuggestionTest {
    @Test fun recommendationIsVisibleBeforeBacklogAndOrdinaryStatus() {
        val ui = OverlayUiState(phase = CaptionPhase.WAITING, suggestedLanguageCode = "ja", skippedTranslations = 3)
        assertTrue(overlayStatusLabel(ui).startsWith("일본어 전환 추천"))
        assertEquals(CaptionPhase.STOPPING.label, overlayStatusLabel(ui.copy(stopping = true, phase = CaptionPhase.STOPPING)))
    }

    @Test fun recommendationUsesTheMenuOnlyWhileExpandedAndVisible() {
        val ui = OverlayUiState(suggestedLanguageCode = "ja")
        assertFalse(overlayChromeState(ui, followingLatest = true).expandedControls)
        val expanded = ui.copy(controlsExpanded = true)
        assertTrue(overlayChromeState(expanded, followingLatest = true).expandedControls)
        assertFalse(overlayChromeState(expanded.copy(minimized = true), followingLatest = true).expandedControls)
    }

    @Test fun suggestionExpansionDoesNotOverwriteTheUsersCompactHeight() {
        val preferred = OverlayGeometry(0, 0, 220, 160)
        val geometry = OverlayGeometryState(preferred)
        val bounds = OverlayBounds(0, 0, 400, 800)
        val compact = geometry.display(bounds, 220, 108)
        val menu = placeOverlayMenu(compact, bounds, desiredHeight = 180, minCaptionHeight = 140)
        assertEquals(340, menu.window.height)
        assertEquals(preferred, geometry.preferred)
        assertEquals(compact, geometry.display(bounds, 220, 108))
    }
}
