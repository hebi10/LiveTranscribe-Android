package com.charles.livecaptionn.monetization

enum class AdFreeStatus { UNKNOWN, ACTIVE, INACTIVE }

data class SubscriptionPlan(val id: String, val label: String, val price: String)

data class SubscriptionUiState(
    val status: AdFreeStatus = AdFreeStatus.UNKNOWN,
    val monthly: SubscriptionPlan? = null,
    val yearly: SubscriptionPlan? = null,
    val purchaseReady: Boolean = false,
    val message: String = "Google Play 구독 정보를 확인 중입니다.",
    val planMessage: String = ""
)

data class ConsentUiState(
    val adsAllowed: Boolean = false,
    val privacyOptionsRequired: Boolean = false
)

internal object AdPlacementPolicy {
    const val PRODUCT_ID = "remove_ads"
    const val MONTHLY_BASE_PLAN = "monthly"
    const val YEARLY_BASE_PLAN = "yearly"

    fun subscriptionTitle(adsEnabled: Boolean) =
        if (adsEnabled) "광고 제거 구독" else "기존 구독 확인·관리"

    fun activeSubscriptionMessage(adsEnabled: Boolean) =
        if (adsEnabled) "광고 제거 구독이 적용되었습니다." else "기존 광고 제거 구독이 활성 상태입니다."

    fun canShowHomeBanner(
        configured: Boolean, consent: Boolean, status: AdFreeStatus,
        recording: Boolean, mainScreen: Boolean
    ): Boolean = configured && consent && status == AdFreeStatus.INACTIVE &&
        !recording && mainScreen

    fun canStartCheckout(hasBackend: Boolean, offerAvailable: Boolean, recording: Boolean) =
        hasBackend && offerAvailable && !recording
}
