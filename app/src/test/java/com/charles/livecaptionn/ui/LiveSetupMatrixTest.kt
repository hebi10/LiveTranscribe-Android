package com.charles.livecaptionn.ui

import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.translation.ModelSetupStage
import com.charles.livecaptionn.translation.TranslationModelState
import org.junit.Assert.*
import org.junit.Test

class LiveSetupMatrixTest {
    @Test fun everySelectionUsesOnlyItsOwnRequirements() {
        var checked = 0
        for (task in CaptionTask.entries)
            for (engine in CaptionProcessingEngine.entries)
                for (source in AudioSource.entries)
                    for (placement in CaptionPlacement.entries) {
                        val online = engine == CaptionProcessingEngine.OPENAI
                        val split = placement == CaptionPlacement.SPLIT_SCREEN
                        val missing = MainUiState(settings = CaptionSettings(
                            task = task, processingEngine = engine, audioSource = source,
                            captionPlacement = placement
                        ))
                        val first = missing.setupState()
                        assertEquals(if (split) 2 else 3, first.totalSteps)
                        assertEquals(if (online) SetupStep.OPEN_AI_KEY else SetupStep.AUDIO_PERMISSION, first.nextStep)
                        assertEquals(!split, first.overlayPermissionRequired)
                        val mic = missing.copy(hasOpenAiApiKey = online, micPermissionGranted = true)
                        if (!split) assertEquals(SetupStep.OVERLAY_PERMISSION, mic.setupState().nextStep)
                        val ready = TranslationModelState("auto", ModelSetupStage.READY)
                        val permissions = mic.copy(overlayPermissionGranted = !split)
                        if (!online) assertEquals(SetupStep.MODELS, permissions.setupState().nextStep)
                        val complete = when {
                            online -> permissions
                            task == CaptionTask.TRANSCRIBE -> permissions.copy(recognitionModel = ready)
                            else -> permissions.copy(translationModel = ready)
                        }
                        assertTrue(complete.setupState().isComplete)
                        assertEquals(HomeActionKind.START, complete.homeAction(false).kind)
                        assertFalse(complete.setupState(startPending = true).isVisible)
                        assertEquals(HomeActionKind.STOP, complete.homeAction(true).kind)
                        checked++
                    }
        assertEquals(24, checked)
    }

    @Test fun exampleRespectsEnginePlacementAndOriginalPreference() {
        val settings = CaptionSettings(showOriginal = true, textSizeSp = 32f)
        val popup = settings.previewText(CaptionPlacement.POPUP)
        assertEquals(32f, popup.sizeSp)
        assertTrue(popup.primary.contains("기기"))
        assertNotNull(popup.original)
        val bubble = settings.previewText(CaptionPlacement.BUBBLE)
        assertEquals(settings.bubbleTextSizeSp, bubble.sizeSp)
        assertNull(bubble.original)
        assertNull(settings.copy(readingFocusMode = true).previewText(CaptionPlacement.POPUP).original)
        val online = settings.copy(processingEngine = CaptionProcessingEngine.OPENAI)
        assertNull(online.previewText(CaptionPlacement.SPLIT_SCREEN).original)
        val transcript = settings.copy(task = CaptionTask.TRANSCRIBE, sourceLanguageCode = "ja")
            .previewText(CaptionPlacement.SPLIT_SCREEN)
        assertTrue(transcript.primary.contains("端末"))
        assertNull(transcript.original)
    }
}
