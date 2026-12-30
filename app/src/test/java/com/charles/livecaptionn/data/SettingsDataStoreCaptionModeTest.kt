package com.charles.livecaptionn.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.intPreferencesKey
import com.charles.livecaptionn.settings.TranslationDuration
import androidx.datastore.preferences.core.stringPreferencesKey
import com.charles.livecaptionn.settings.CaptionTask
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsDataStoreCaptionModeTest {
    @Test fun durationDefaultsToThirtyAndSurvivesUnrelatedSettingsEdits() {
        val preferences = mutablePreferencesOf()
        assertEquals(30, SettingsDataStore.readSettings(preferences).duration.minutes)
        for (minutes in listOf(30, 60, 90, 120, 150, 180)) {
            SettingsDataStore.updatePreferences(preferences) {
                it.copy(duration = TranslationDuration.fromMinutes(minutes))
            }
            SettingsDataStore.updatePreferences(preferences) { it.copy(saveHistory = !it.saveHistory) }
            assertEquals(minutes, SettingsDataStore.readSettings(preferences).duration.minutes)
        }
        preferences[intPreferencesKey("translation_duration_minutes")] = 0
        assertEquals(30, SettingsDataStore.readSettings(preferences).duration.minutes)
    }

    @Test fun legacyEngineNeverChangesTaskOrLanguage() {
        val engine = stringPreferencesKey("caption_processing_engine")
        val task = stringPreferencesKey("caption_task")
        val preferences = mutablePreferencesOf(stringPreferencesKey("source") to "ja")

        for (value in listOf(null, "OFFLINE", "OPENAI", "unknown")) {
            if (value != null) {
                preferences[engine] = value
                preferences[task] = "unknown"
            }
            val settings = SettingsDataStore.readSettings(preferences)
            assertEquals(CaptionTask.TRANSLATE, settings.task)
            assertEquals("ja", settings.sourceLanguageCode)
            assertEquals(com.charles.livecaptionn.settings.CaptionSettings().copy(sourceLanguageCode = "ja"), settings)
        }
    }

}
