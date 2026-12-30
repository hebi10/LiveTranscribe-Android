package com.charles.livecaptionn

import com.charles.livecaptionn.ui.MainUiState
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainUiStateFilterTest {
    private val ready = MainUiState(
        micPermissionGranted = true,
        overlayPermissionGranted = true,
        cloudRelayAvailable = true
    )

    @Test fun allSupportedLanguagesRequireTheConfiguredRelay() {
        for (language in listOf("auto", "en", "ja")) {
            val state = ready.copy(settings = CaptionSettings(sourceLanguageCode = language))
            assertTrue(state.canStart)
            assertFalse(state.copy(cloudRelayAvailable = false).canStart)
        }
    }

    @Test fun bothAudioSourcesRequireRecordAudioAndOverlayPermissions() {
        for (audioSource in AudioSource.entries) {
            val state = ready.copy(settings = ready.settings.copy(audioSource = audioSource))
            assertTrue(state.canStart)
            assertFalse(state.copy(micPermissionGranted = false).canStart)
            assertFalse(state.copy(overlayPermissionGranted = false).canStart)
        }
    }
}
