package com.charles.livecaptionn.ui

/** Permission copy reflects the existing Activity actions; no permission checks are changed. */
internal fun MainSetupState.audioPermissionGuidance(): String = when (audioPermissionAction) {
    AudioPermissionAction.REQUEST ->
        "동영상 음성·마이크 번역에는 Android 마이크 권한이 필요합니다."
    AudioPermissionAction.OPEN_SETTINGS ->
        "마이크 권한을 다시 허용하려면 Android 앱 설정으로 이동한 뒤 이 화면으로 돌아오세요."
    AudioPermissionAction.GRANTED -> "마이크 권한 허용 완료"
}

internal fun MainSetupState.overlayPermissionGuidance(): String =
    "팝업·버블 자막에는 '다른 앱 위에 표시' 권한이 필요합니다. 분할 화면은 이 권한 없이 사용할 수 있습니다. 설정에서 허용하고 앱으로 돌아오세요."
