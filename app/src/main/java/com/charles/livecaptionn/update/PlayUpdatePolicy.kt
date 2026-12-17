package com.charles.livecaptionn.update

internal enum class UpdatePhase { UNAVAILABLE, FLEXIBLE, STORE_ONLY, DOWNLOADING, DOWNLOADED }
internal enum class UpdatePrompt { DOWNLOAD, STORE, INSTALL }

internal fun updatePrompt(
    phase: UpdatePhase,
    canInterrupt: Boolean,
    offerDeferred: Boolean,
    installDeferred: Boolean,
    failed: Boolean,
): UpdatePrompt? {
    if (!canInterrupt) return null
    return when (phase) {
        UpdatePhase.FLEXIBLE -> UpdatePrompt.DOWNLOAD.takeUnless { offerDeferred && !failed }
        UpdatePhase.STORE_ONLY -> UpdatePrompt.STORE.takeUnless { offerDeferred && !failed }
        UpdatePhase.DOWNLOADED -> UpdatePrompt.INSTALL.takeUnless { installDeferred }
        UpdatePhase.UNAVAILABLE, UpdatePhase.DOWNLOADING -> null
    }
}

internal enum class ManualCheck(val label: String) {
    IDLE(""),
    CHECKING("Google Play에서 버전을 확인하고 있습니다."),
    CURRENT("이 기기에서 설치할 수 있는 최신 버전입니다."),
    AVAILABLE("새 버전이 있습니다. Google Play에서 업데이트할 수 있습니다."),
    DOWNLOADING("Google Play에서 업데이트를 진행하고 있습니다."),
    DOWNLOADED("업데이트 파일을 받았습니다. 홈에서 설치 안내를 확인하세요."),
    OFFLINE("인터넷에 연결한 뒤 다시 확인하세요. (UPD-01)"),
    UNKNOWN("업데이트를 확인하지 못했습니다. Play 스토어 연결을 확인하세요. (UPD-02)"),
    NO_STORE("이 기기에서 Play 스토어를 열 수 없습니다. (UPD-03)")
}

internal fun manualCheckResult(phase: UpdatePhase, confirmedCurrent: Boolean): ManualCheck =
    when (phase) {
        UpdatePhase.UNAVAILABLE -> if (confirmedCurrent) ManualCheck.CURRENT else ManualCheck.UNKNOWN
        UpdatePhase.FLEXIBLE, UpdatePhase.STORE_ONLY -> ManualCheck.AVAILABLE
        UpdatePhase.DOWNLOADING -> ManualCheck.DOWNLOADING
        UpdatePhase.DOWNLOADED -> ManualCheck.DOWNLOADED
    }
