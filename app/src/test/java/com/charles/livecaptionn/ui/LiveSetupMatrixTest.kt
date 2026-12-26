package com.charles.livecaptionn.ui

import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionDisplayMode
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
                        ), cloudRelayAvailable = true)
                        val first = missing.setupState()
                        assertEquals(if (split) 2 else 3, first.totalSteps)
                        assertEquals(SetupStep.AUDIO_PERMISSION, first.nextStep)
                        assertEquals(HomeActionKind.AUDIO_PERMISSION, missing.homeAction(false).kind)
                        assertEquals(!split, first.overlayPermissionRequired)
                        val mic = missing.copy(micPermissionGranted = true)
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

    @Test fun inactiveModelDoesNotClaimThatUnverifiedFilesAreMissing() {
        val partial = TranslationModelState(stage = ModelSetupStage.NOT_DOWNLOADED,
            downloadedBytes = 900_000_000, totalBytes = 2_100_000_000)
        val speech = MainUiState(settings = CaptionSettings(task = CaptionTask.TRANSCRIBE,
            processingEngine = CaptionProcessingEngine.OFFLINE),
            translationModel = partial)
        assertNull(speech.modelDetails(CaptionTask.TRANSLATE))
        assertNotNull(speech.modelDetails(CaptionTask.TRANSCRIBE))
        val online = speech.copy(settings = CaptionSettings(processingEngine = CaptionProcessingEngine.OPENAI))
        assertNull(online.modelDetails(CaptionTask.TRANSLATE))
        assertNull(online.modelDetails(CaptionTask.TRANSCRIBE))
        for (stage in listOf(ModelSetupStage.READY, ModelSetupStage.DOWNLOADING)) {
            val known = online.copy(translationModel = partial.copy(stage = stage))
            assertEquals(stage, known.modelDetails(CaptionTask.TRANSLATE)?.modelStage)
        }
    }

    @Test fun focusPreviewPreservesListOriginalsAndUsesTheActualPopupOpacity() {
        val focus = CaptionSettings(processingEngine = CaptionProcessingEngine.OFFLINE, readingFocusMode = true, showOriginal = true,
            bubbleShowOriginal = true, overlayOpacity = 0.2f)
        val list = focus.copy(captionDisplayMode = CaptionDisplayMode.CHAT)
        for (placement in listOf(CaptionPlacement.POPUP, CaptionPlacement.SPLIT_SCREEN)) {
            assertNull(focus.previewText(placement).original)
            assertNotNull(list.previewText(placement).original)
        }
        assertNull(list.previewText(CaptionPlacement.BUBBLE).original)
        assertEquals(0.94f, focus.previewText(CaptionPlacement.POPUP).opacity, 0f)
        assertEquals(0.2f, list.previewText(CaptionPlacement.POPUP).opacity, 0f)
        assertEquals(1f, list.previewText(CaptionPlacement.SPLIT_SCREEN).opacity, 0f)
        assertEquals(1f, focus.copy(overlayOpacity = 1f).previewText(CaptionPlacement.POPUP).opacity, 0f)
    }

    @Test fun exampleRespectsEnginePlacementAndOriginalPreference() {
        val settings = CaptionSettings(processingEngine = CaptionProcessingEngine.OFFLINE, showOriginal = true, textSizeSp = 32f)
        val popup = settings.previewText(CaptionPlacement.POPUP)
        assertEquals(32f, popup.sizeSp)
        assertEquals(0.92f, popup.opacity, 0f)
        assertEquals(0.85f, settings.copy(overlayOpacity = 0.85f).previewText(CaptionPlacement.POPUP).opacity, 0f)
        assertEquals("이제 산을 넘어갑니다.", popup.primary)
        assertNotNull(popup.original)
        val bubble = settings.previewText(CaptionPlacement.BUBBLE)
        assertEquals(settings.bubbleTextSizeSp, bubble.sizeSp)
        assertNull(bubble.original)
        assertNull(settings.copy(readingFocusMode = true).previewText(CaptionPlacement.POPUP).original)
        val online = settings.copy(processingEngine = CaptionProcessingEngine.OPENAI)
        assertNull(online.previewText(CaptionPlacement.SPLIT_SCREEN).original)
        val transcript = settings.copy(task = CaptionTask.TRANSCRIBE, sourceLanguageCode = "ja")
            .previewText(CaptionPlacement.SPLIT_SCREEN)
        assertEquals("もうすぐ山を越えます。", transcript.primary)
        assertNull(transcript.original)
    }
}
