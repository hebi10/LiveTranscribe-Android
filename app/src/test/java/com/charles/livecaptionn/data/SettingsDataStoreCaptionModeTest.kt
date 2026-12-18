package com.charles.livecaptionn.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionTask
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsDataStoreCaptionModeTest {
    @Test fun legacyAndUnknownValuesUseOnlineWithNoInheritedConsent() {
        val engine = stringPreferencesKey("caption_processing_engine")
        val task = stringPreferencesKey("caption_task")
        val preferences = mutablePreferencesOf(stringPreferencesKey("source") to "ja",
            androidx.datastore.preferences.core.booleanPreferencesKey("save_history") to true)

        for (value in listOf(null, "unknown", "OFFLINE")) {
            if (value != null) {
                preferences[engine] = value
                preferences[task] = value
            }
            val settings = SettingsDataStore.readSettings(preferences)
            assertEquals(false, settings.saveHistory)
            assertEquals(CaptionProcessingEngine.OPENAI, settings.processingEngine)
            assertEquals(CaptionTask.TRANSLATE, settings.task)
            assertEquals("ja", settings.sourceLanguageCode)
        }
    }

    @Test fun engineAndTaskPersistIndependentlyAcrossUnrelatedUpdates() {
        for (engine in CaptionProcessingEngine.entries) {
            for (task in CaptionTask.entries) {
                val preferences = mutablePreferencesOf()
                SettingsDataStore.updatePreferences(preferences) { it.copy(processingEngine = engine) }
                SettingsDataStore.updatePreferences(preferences) { it.copy(task = task) }
                SettingsDataStore.updatePreferences(preferences) { it.copy(saveHistory = true) }

                val settings = SettingsDataStore.readSettings(preferences)
                assertEquals(CaptionProcessingEngine.OPENAI, settings.processingEngine)
                assertEquals(task, settings.task)
                assertEquals(true, settings.saveHistory)
            }
        }
    }
}
