package com.charles.livecaptionn.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.intPreferencesKey
import com.charles.livecaptionn.settings.TranslationDuration
import androidx.datastore.preferences.core.stringPreferencesKey
import com.charles.livecaptionn.settings.CaptionProcessingEngine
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

    @Test fun firstRunUsesOnlineTranslationUntilAnEngineIsSelected() {
        val preferences = mutablePreferencesOf()
        val fresh = SettingsDataStore.readSettings(preferences)
        assertEquals(CaptionProcessingEngine.OPENAI, fresh.processingEngine)
        assertEquals(CaptionTask.TRANSLATE, fresh.task)
        SettingsDataStore.updatePreferences(preferences) { it.copy(processingEngine = CaptionProcessingEngine.OFFLINE) }
        SettingsDataStore.updatePreferences(preferences) { it.copy(saveHistory = true) }
        assertEquals(CaptionProcessingEngine.OFFLINE, SettingsDataStore.readSettings(preferences).processingEngine)
    }

    @Test fun missingEngineDefaultsToOnlineButCorruptValuesFailClosed() {
        val engine = stringPreferencesKey("caption_processing_engine")
        val task = stringPreferencesKey("caption_task")
        val preferences = mutablePreferencesOf(stringPreferencesKey("source") to "ja")

        for (value in listOf(null, "unknown")) {
            if (value != null) {
                preferences[engine] = value
                preferences[task] = value
            }
            val settings = SettingsDataStore.readSettings(preferences)
            assertEquals(if (value == null) CaptionProcessingEngine.OPENAI else CaptionProcessingEngine.OFFLINE,
                settings.processingEngine)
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
                assertEquals(engine, settings.processingEngine)
                assertEquals(task, settings.task)
                assertEquals(true, settings.saveHistory)
            }
        }
    }
}
