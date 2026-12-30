package com.charles.livecaptionn.ui

import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionDisplayMode
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CaptionTask
import org.junit.Assert.*
import org.junit.Test

class LiveSetupMatrixTest {
    @Test fun everySelectionRequiresTheRelayThenOnlyItsOwnPermissions() {
        val values = listOf(false, true)
        var checked = 0
        for (task in CaptionTask.entries) {
            for (source in AudioSource.entries) {
                for (placement in CaptionPlacement.entries) {
                    val settings = CaptionSettings(task = task, audioSource = source, captionPlacement = placement)
                    val split = placement == CaptionPlacement.SPLIT_SCREEN
                    for (relay in values) for (audio in values) for (overlay in values) {
                        val state = MainUiState(settings = settings, cloudRelayAvailable = relay,
                            micPermissionGranted = audio, overlayPermissionGranted = overlay)
                        val setup = state.setupState()
                        val action = state.homeAction(false)
                        assertEquals(if (split) 2 else 3, setup.totalSteps)
                        assertEquals(!split, setup.overlayPermissionRequired)
                        val expected = when {
                            !relay -> SetupStep.CLOUD_RELAY
                            !audio -> SetupStep.AUDIO_PERMISSION
                            !split && !overlay -> SetupStep.OVERLAY_PERMISSION
                            else -> null
                        }
                        assertEquals(expected, setup.nextStep)
                        assertEquals(expected == null, state.canStart)
                        assertEquals(expected == null, setup.isComplete)
                        assertEquals(when (expected) {
                            SetupStep.CLOUD_RELAY -> HomeActionKind.BLOCKED
                            SetupStep.AUDIO_PERMISSION -> HomeActionKind.AUDIO_PERMISSION
                            SetupStep.OVERLAY_PERMISSION -> HomeActionKind.OVERLAY_PERMISSION
                            null -> HomeActionKind.START
                        }, action.kind)
                        assertEquals(relay, action.enabled)
                        assertFalse(state.setupState(startPending = true).isVisible)
                        assertEquals(HomeActionKind.STOP, state.homeAction(true).kind)
                        checked++
                    }
                }
            }
        }
        assertEquals(96, checked)
    }

    @Test fun focusAndChatPreviewsOnlyShowTheTranslatedLineAndUseTheActualOpacity() {
        val focus = CaptionSettings(readingFocusMode = true, showOriginal = true,
            bubbleShowOriginal = true, overlayOpacity = 0.2f)
        val list = focus.copy(captionDisplayMode = CaptionDisplayMode.CHAT)
        for (placement in listOf(CaptionPlacement.POPUP, CaptionPlacement.SPLIT_SCREEN)) {
            assertNull(focus.previewText(placement).original)
            assertNull(list.previewText(placement).original)
        }
        assertNull(list.previewText(CaptionPlacement.BUBBLE).original)
        assertEquals(0.94f, focus.previewText(CaptionPlacement.POPUP).opacity, 0f)
        assertEquals(0.2f, list.previewText(CaptionPlacement.POPUP).opacity, 0f)
        assertEquals(1f, list.previewText(CaptionPlacement.SPLIT_SCREEN).opacity, 0f)
        assertEquals(1f, focus.copy(overlayOpacity = 1f).previewText(CaptionPlacement.POPUP).opacity, 0f)
    }

    @Test fun exampleRespectsTaskPlacementAndInputLanguage() {
        val settings = CaptionSettings(showOriginal = true, textSizeSp = 32f)
        val popup = settings.previewText(CaptionPlacement.POPUP)
        assertEquals(32f, popup.sizeSp)
        assertEquals(0.92f, popup.opacity, 0f)
        assertEquals(0.85f, settings.copy(overlayOpacity = 0.85f).previewText(CaptionPlacement.POPUP).opacity, 0f)
        assertEquals("이제 산을 넘어갑니다.", popup.primary)
        assertNull(popup.original)
        val bubble = settings.previewText(CaptionPlacement.BUBBLE)
        assertEquals(settings.bubbleTextSizeSp, bubble.sizeSp)
        assertNull(bubble.original)
        assertNull(settings.copy(readingFocusMode = true).previewText(CaptionPlacement.POPUP).original)
        assertNull(settings.previewText(CaptionPlacement.SPLIT_SCREEN).original)
        val transcript = settings.copy(task = CaptionTask.TRANSCRIBE, sourceLanguageCode = "ja")
            .previewText(CaptionPlacement.SPLIT_SCREEN)
        assertEquals("もうすぐ山を越えます。", transcript.primary)
        assertNull(transcript.original)
    }
}
