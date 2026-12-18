package com.charles.livecaptionn

import com.charles.livecaptionn.ui.*
import com.charles.livecaptionn.settings.*
import com.charles.livecaptionn.service.CaptionRuntimeState
import org.junit.Assert.*
import org.junit.Test

class MainUiStateFilterTest {
    @Test fun readyWalletDoesNotReplacePermissions() {
        val ready = MainUiState(signedIn = true, accountReady = true,
            micPermissionGranted = true, overlayPermissionGranted = true)
        for (audioSource in AudioSource.entries) {
            val state = ready.copy(settings = ready.settings.copy(audioSource = audioSource))
            assertTrue(state.canStart)
            assertFalse(state.copy(micPermissionGranted = false).canStart)
            assertFalse(state.copy(overlayPermissionGranted = false).canStart)
            assertFalse(state.copy(accountBusy = true).canStart)
            assertFalse(state.copy(signedIn = false).canStart)
        }
    }
}
