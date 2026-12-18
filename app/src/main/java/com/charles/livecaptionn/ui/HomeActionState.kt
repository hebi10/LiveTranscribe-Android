package com.charles.livecaptionn.ui

import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionTask

internal enum class HomeActionKind {
    START, STOP, AUDIO_PERMISSION, OVERLAY_PERMISSION, BLOCKED
}

internal data class HomeActionState(
    val kind: HomeActionKind,
    val label: String,
    val enabled: Boolean
)

internal fun MainUiState.homeAction(
    startPending: Boolean,
    setup: MainSetupState = setupState(startPending)
): HomeActionState = when {
    runtime.stopping -> HomeActionState(HomeActionKind.STOP, "종료 중", false)
    startPending -> HomeActionState(HomeActionKind.STOP, "요청 취소", true)
    runtime.running -> HomeActionState(HomeActionKind.STOP,
        if (runtime.captionTask == CaptionTask.TRANSCRIBE) "자막 중지" else "번역 중지", true)
    accountBusy -> HomeActionState(HomeActionKind.BLOCKED, "계정 확인 중", false)
    onlinePending -> HomeActionState(HomeActionKind.BLOCKED, "온라인 번역 준비 중", false)
    canStart -> HomeActionState(HomeActionKind.START, when {
        runtime.restartLanguageCode != null -> "번역 다시 시작"
        settings.captionPlacement == CaptionPlacement.SPLIT_SCREEN -> "분할 자막 시작"
        settings.captionPlacement == CaptionPlacement.BUBBLE -> "버블 자막 시작"
        else -> "팝업 자막 시작"
    }, true)
    else -> when (setup.nextStep) {
        SetupStep.AUDIO_PERMISSION -> HomeActionState(HomeActionKind.AUDIO_PERMISSION,
            if (setup.audioPermissionAction == AudioPermissionAction.OPEN_SETTINGS)
                "앱 설정에서 마이크 허용" else "음성 캡처 권한 허용", true)
        SetupStep.OVERLAY_PERMISSION -> HomeActionState(HomeActionKind.OVERLAY_PERMISSION, "자막 표시 권한 허용", true)
        SetupStep.ACCOUNT -> HomeActionState(HomeActionKind.BLOCKED, when {
            !signedIn -> "로그인 후 시작할 수 있어요"
            balanceSeconds == 0L -> "이용 시간을 충전해 주세요"
            else -> "계정과 잔액 확인 필요"
        }, false)
        null -> HomeActionState(HomeActionKind.BLOCKED, "시작 준비 확인 중", false)
    }
}
