package com.charles.livecaptionn.ui

import com.charles.livecaptionn.settings.CaptionTask

internal enum class HomeActionKind {
    START, STOP, AUDIO_PERMISSION, OVERLAY_PERMISSION, BLOCKED
}

internal data class HomeActionState(
    val kind: HomeActionKind,
    val label: String,
    val enabled: Boolean
) {
    // Never let a tap on the generic start button grant a permission.
    val opensPreparation: Boolean get() = kind != HomeActionKind.START &&
        kind != HomeActionKind.STOP
    val homeLabel: String get() = if (opensPreparation) "자막 시작" else label
}

/** Only transport failures offer a fresh, user-initiated session with the usual consent checks. */
internal val MainUiState.canReconnect: Boolean
    get() = !runtime.running && !runtime.stopping && canStart &&
        runtime.lastError?.let { error ->
            error.endsWith("(OA-05)") || error.endsWith("(OA-06)") || error.endsWith("(OA-07)")
        } == true

internal fun MainUiState.homeAction(
    startPending: Boolean,
    setup: MainSetupState = setupState(startPending)
): HomeActionState = when {
    runtime.stopping -> HomeActionState(HomeActionKind.STOP, "종료 중", false)
    startPending -> HomeActionState(HomeActionKind.STOP, "요청 취소", true)
    runtime.running -> HomeActionState(HomeActionKind.STOP,
        if (runtime.captionTask == CaptionTask.TRANSCRIBE) "자막 중지" else "번역 중지", true)
    canStart -> HomeActionState(HomeActionKind.START, when {
        runtime.restartLanguageCode != null -> "번역 다시 시작"
        canReconnect -> "다시 연결"
        else -> "자막 시작"
    }, true)
    else -> when (setup.nextStep) {
        SetupStep.AUDIO_PERMISSION -> HomeActionState(HomeActionKind.AUDIO_PERMISSION,
            if (setup.audioPermissionAction == AudioPermissionAction.OPEN_SETTINGS)
                "앱 설정에서 마이크 허용" else "음성 캡처 권한 허용", true)
        SetupStep.OVERLAY_PERMISSION -> HomeActionState(HomeActionKind.OVERLAY_PERMISSION, "자막 표시 권한 허용", true)
        SetupStep.CLOUD_RELAY -> HomeActionState(HomeActionKind.BLOCKED, "온라인 자막 이용 불가", false)
        null -> HomeActionState(HomeActionKind.BLOCKED, "시작 준비 확인 중", false)
    }
}
