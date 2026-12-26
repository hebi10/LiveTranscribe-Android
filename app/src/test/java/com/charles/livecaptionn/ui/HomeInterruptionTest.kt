package com.charles.livecaptionn.ui

import com.charles.livecaptionn.translation.ModelSetupStage
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.translation.TranslationModelState
import org.junit.Assert.*
import org.junit.Test

class HomeInterruptionTest {
    @Test fun neitherModelCanBeInterruptedByAnOffer() {
        val ready = TranslationModelState(stage = ModelSetupStage.READY)
        val idle = MainUiState(settings = CaptionSettings(processingEngine = CaptionProcessingEngine.OFFLINE),
            translationModel = ready, recognitionModel = ready)
        assertTrue(idle.canShowHomeOffer(false))
        assertFalse(idle.canShowHomeOffer(true))
        assertFalse(idle.copy(openAiKeyBusy = true).canShowHomeOffer(false))
        for (stage in listOf(ModelSetupStage.CHECKING, ModelSetupStage.DOWNLOADING)) {
            val busy = TranslationModelState(stage = stage)
            assertFalse(idle.copy(translationModel = busy).canShowHomeOffer(false))
            assertFalse(idle.copy(recognitionModel = busy).canShowHomeOffer(false))
        }
    }
}
