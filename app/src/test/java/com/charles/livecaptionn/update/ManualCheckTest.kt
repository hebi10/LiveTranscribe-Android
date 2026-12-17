package com.charles.livecaptionn.update

import org.junit.Assert.assertEquals
import org.junit.Test

class ManualCheckTest {
    @Test fun missingPlayDataIsNotEvidenceOfAnUpToDateInstall() {
        assertEquals(ManualCheck.UNKNOWN, manualCheckResult(UpdatePhase.UNAVAILABLE, false))
        assertEquals(ManualCheck.CURRENT, manualCheckResult(UpdatePhase.UNAVAILABLE, true))
        assertEquals(ManualCheck.AVAILABLE, manualCheckResult(UpdatePhase.STORE_ONLY, false))
        assertEquals(ManualCheck.AVAILABLE, manualCheckResult(UpdatePhase.FLEXIBLE, false))
        assertEquals(ManualCheck.DOWNLOADING, manualCheckResult(UpdatePhase.DOWNLOADING, true))
        assertEquals(ManualCheck.DOWNLOADED, manualCheckResult(UpdatePhase.DOWNLOADED, false))
    }
}
