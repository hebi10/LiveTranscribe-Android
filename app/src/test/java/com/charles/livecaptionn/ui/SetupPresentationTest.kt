package com.charles.livecaptionn.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupPresentationTest {
    @Test fun permissionGuidanceDistinguishesRequestFromSettingsRecovery() {
        val request = MainSetupState(audioPermissionAction = AudioPermissionAction.REQUEST)
        assertEquals("동영상 음성·마이크 번역에는 Android 마이크 권한이 필요합니다.",
            request.audioPermissionGuidance())
        val denied = request.copy(audioPermissionAction = AudioPermissionAction.OPEN_SETTINGS)
        assertTrue(denied.audioPermissionGuidance().contains("Android 앱 설정"))
        assertTrue(denied.audioPermissionGuidance().contains("돌아오세요"))
        assertEquals("마이크 권한 허용 완료",
            request.copy(audioPermissionAction = AudioPermissionAction.GRANTED)
                .audioPermissionGuidance())
    }

    @Test fun overlayPermissionGuidanceRemainsPopupSpecific() {
        val popup = MainSetupState(isVisible = true, cloudRelayAvailable = true, overlayPermissionRequired = true,
            overlayPermissionNeeded = true)
        assertEquals(SetupStep.OVERLAY_PERMISSION, popup.nextStep)
        assertTrue(popup.overlayPermissionGuidance().contains("팝업·버블 자막"))
        assertTrue(popup.overlayPermissionGuidance().contains("분할 화면은 이 권한 없이"))
        assertNull(popup.copy(overlayPermissionRequired = false).nextStep)
    }
}
