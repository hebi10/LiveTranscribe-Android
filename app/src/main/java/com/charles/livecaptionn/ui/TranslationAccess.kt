package com.charles.livecaptionn.ui

/** UI preflight only. The relay revalidates the signed-in account and usage atomically. */
internal fun translationBlock(
    metering: Boolean, signedIn: Boolean, seconds: Long?, images: Int?,
    imageMode: Boolean = false, savedRetry: Boolean = false,
): String? = when {
    !metering -> null
    !signedIn -> "Google 로그인"
    imageMode && (images == null || images <= 0 && !savedRetry) -> "이미지 한도 확인"
    imageMode -> null
    seconds == null -> "잔액 확인"
    seconds <= 0 -> "시간 충전"
    else -> null
}
