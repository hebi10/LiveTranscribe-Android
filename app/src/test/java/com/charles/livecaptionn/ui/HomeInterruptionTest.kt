package com.charles.livecaptionn.ui

import com.charles.livecaptionn.service.CaptionRuntimeState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeInterruptionTest {
    @Test fun offersCannotInterruptPermissionRequestsOrActiveCaptions() {
        for (configured in listOf(false, true)) {
            val idle = MainUiState(cloudRelayAvailable = configured)
            assertTrue(idle.canShowHomeOffer(startPending = false))
            assertFalse(idle.canShowHomeOffer(startPending = true))
            for (runtime in listOf(
                CaptionRuntimeState(running = true),
                CaptionRuntimeState(running = true, paused = true),
                CaptionRuntimeState(stopping = true)
            )) {
                assertFalse(idle.copy(runtime = runtime).canShowHomeOffer(startPending = false))
            }
        }
    }
}
