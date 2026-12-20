package com.charles.livecaptionn.ui

import com.charles.livecaptionn.data.SettingsRepository
import com.charles.livecaptionn.settings.CaptionSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class CaptionSelection(private val repository: SettingsRepository) {
    // UI writes and the start tap arrive on Main. Wait for pending writes before taking
    // the immutable snapshot used by permission, consent and service startup.
    private val updates = Mutex()

    suspend fun update(transform: (CaptionSettings) -> CaptionSettings) =
        updates.withLock { repository.update(transform) }

    suspend fun snapshot(): CaptionSettings = updates.withLock { repository.settingsFlow.first() }
}
