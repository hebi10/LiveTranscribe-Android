package com.charles.livecaptionn.ui

import com.charles.livecaptionn.data.SettingsRepository
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CaptionTask
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CaptionSelectionTest {
    @Test fun instantStartSeesTheChosenEngineAndTaskEvenWithASlowWrite() = runTest {
        val unlock = CompletableDeferred<Unit>()
        val preferences = object : SettingsRepository {
            override val settingsFlow = MutableStateFlow(CaptionSettings(
                task = CaptionTask.TRANSCRIBE, processingEngine = CaptionProcessingEngine.OFFLINE
            ))
            override suspend fun update(transform: (CaptionSettings) -> CaptionSettings) {
                unlock.await()
                settingsFlow.value = transform(settingsFlow.value)
            }
        }
        val selection = CaptionSelection(preferences)
        launch(start = CoroutineStart.UNDISPATCHED) {
            selection.update { it.copy(processingEngine = CaptionProcessingEngine.OPENAI) }
        }
        launch(start = CoroutineStart.UNDISPATCHED) {
            selection.update { it.copy(task = CaptionTask.TRANSLATE) }
        }
        val start = async(start = CoroutineStart.UNDISPATCHED) { selection.snapshot() }
        assertEquals(CaptionProcessingEngine.OFFLINE, preferences.settingsFlow.value.processingEngine)
        assertFalse(start.isCompleted)
        unlock.complete(Unit)
        assertEquals(CaptionProcessingEngine.OPENAI, start.await().processingEngine)
        assertEquals(CaptionTask.TRANSLATE, start.await().task)
    }
}
