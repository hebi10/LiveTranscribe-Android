package com.charles.livecaptionn.ui

import org.junit.Assert.*
import org.junit.Test

class TranslationAccessTest {
    @Test fun existingUsersKeepAccessUntilMeteringStarts() {
        assertNull(translationBlock(false, false, null, null))
    }

    @Test fun missingAndEmptyBalancesHaveDifferentRecoverySteps() {
        assertEquals("Google 로그인", translationBlock(true, false, 300, 3))
        assertEquals("잔액 확인", translationBlock(true, true, null, 3))
        assertEquals("시간 충전", translationBlock(true, true, 0, 5))
        assertNull(translationBlock(true, true, 1, 0))
    }

    @Test fun imageLimitIsIndependentAndSavedPartialPagesMayRetry() {
        assertNull(translationBlock(true, true, 0, 1, imageMode = true))
        assertEquals("이미지 한도 확인", translationBlock(true, true, 600, 0, imageMode = true))
        assertNull(translationBlock(true, true, 0, 0, imageMode = true, savedRetry = true))
        assertEquals("Google 로그인", translationBlock(true, false, 0, 0, true, true))
        assertEquals("이미지 한도 확인", translationBlock(true, true, 600, null, true, true))
    }
}
