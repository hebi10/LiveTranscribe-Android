package com.charles.livecaptionn

import com.charles.livecaptionn.monetization.AdFreeStatus
import com.charles.livecaptionn.monetization.AdPlacementPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonetizationPolicyTest {
    @Test fun adFreeBuildOffersManagementWithoutImplyingANewPurchase() {
        assertEquals("기존 구독 확인·관리", AdPlacementPolicy.subscriptionTitle(false))
        assertEquals("기존 광고 제거 구독이 활성 상태입니다.", AdPlacementPolicy.activeSubscriptionMessage(false))
        assertEquals("광고 제거 구독", AdPlacementPolicy.subscriptionTitle(true))
        assertEquals("광고 제거 구독이 적용되었습니다.", AdPlacementPolicy.activeSubscriptionMessage(true))
    }

    @Test fun onlyIdleHomeWithConsentAndVerifiedNoSubscriptionCanShowAds() {
        assertTrue(AdPlacementPolicy.canShowHomeBanner(true, true, AdFreeStatus.INACTIVE, false, true))
        for (status in listOf(AdFreeStatus.UNKNOWN, AdFreeStatus.ACTIVE)) {
            assertFalse(AdPlacementPolicy.canShowHomeBanner(true, true, status, false, true))
        }
        assertFalse(AdPlacementPolicy.canShowHomeBanner(false, true, AdFreeStatus.INACTIVE, false, true))
        assertFalse(AdPlacementPolicy.canShowHomeBanner(true, false, AdFreeStatus.INACTIVE, false, true))
        assertFalse(AdPlacementPolicy.canShowHomeBanner(true, true, AdFreeStatus.INACTIVE, true, true))
        assertFalse(AdPlacementPolicy.canShowHomeBanner(true, true, AdFreeStatus.INACTIVE, false, false))
    }

    @Test fun purchaseFlowCannotStartWithoutVerificationOrWhileRecording() {
        assertTrue(AdPlacementPolicy.canStartCheckout(true, true, false))
        assertFalse(AdPlacementPolicy.canStartCheckout(false, true, false))
        assertFalse(AdPlacementPolicy.canStartCheckout(true, false, false))
        assertFalse(AdPlacementPolicy.canStartCheckout(true, true, true))
    }
}
