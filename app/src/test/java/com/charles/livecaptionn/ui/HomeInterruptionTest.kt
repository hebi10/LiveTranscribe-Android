package com.charles.livecaptionn.ui

import com.charles.livecaptionn.ui.*
import com.charles.livecaptionn.settings.*
import com.charles.livecaptionn.service.CaptionRuntimeState
import org.junit.Assert.*
import org.junit.Test

class HomeInterruptionTest {
    @Test fun offersNeverInterruptAccountActionsOrCapture() {
        val idle = MainUiState()
        assertTrue(idle.canShowHomeOffer(false))
        assertFalse(idle.canShowHomeOffer(true))
        assertFalse(idle.copy(accountBusy = true).canShowHomeOffer(false))
        assertFalse(idle.copy(runtime = CaptionRuntimeState(running = true)).canShowHomeOffer(false))
        assertFalse(idle.copy(runtime = CaptionRuntimeState(stopping = true)).canShowHomeOffer(false))
    }
}
