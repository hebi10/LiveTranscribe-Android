package com.charles.livecaptionn.monetization

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletPolicyTest {
    private val owner = "a".repeat(64)
    private val other = "b".repeat(64)
    private val usageId = "f59fa588-f7b8-477e-a495-21622a92112a"

    @Test fun onlySellKnownTimePacksAtOneHundredWonPerMinute() {
        val expected = mapOf("time_30m" to 3_000, "time_60m" to 6_000, "time_180m" to 18_000)
        for ((product, won) in expected) {
            val pack = requireNotNull(TimePack.find(product))
            val micros = won * 1_000_000L
            assertTrue(pack.matches("KRW", micros))
            assertFalse(pack.matches("KRW", micros + 1L))
            assertFalse(pack.matches("USD", micros))
        }
        assertNull(TimePack.find("remove_ads"))
        assertNull(TimePack.find("time_10m"))
    }

    @Test fun previewIncludesExistingTimeAndHidesUnknownOrOverflowingBalances() {
        val state = WalletState(seconds = 601L)
        assertEquals("40분 1초", state.afterPurchase(TimePack.HALF_HOUR))
        assertEquals("1시간 10분 1초", state.afterPurchase(TimePack.ONE_HOUR))
        assertEquals("3시간 10분 1초", state.afterPurchase(TimePack.THREE_HOURS))
        assertNull(WalletState().afterPurchase(TimePack.HALF_HOUR))
        assertNull(WalletState(seconds = Long.MAX_VALUE).afterPurchase(TimePack.ONE_HOUR))
    }

    @Test fun checkoutRequiresBothSwitchesAndCurrentVerifiedPricesEvenWhenBalanceIsZero() {
        val pack = requireNotNull(TimePack.find("time_60m"))
        val wallet = WalletState(signedIn = true, accountId = owner, seconds = 0, images = 4,
            salesEnabled = true, prices = mapOf(pack to "₩6,000"))
        assertTrue(wallet.canBuy(pack, salesBuild = true, sessionBusy = false))
        assertFalse(wallet.canBuy(pack, salesBuild = false, sessionBusy = false))
        assertFalse(wallet.canBuy(pack, salesBuild = true, sessionBusy = true))
        for (blocked in listOf(wallet.copy(busy = true), wallet.copy(accountId = null),
            wallet.copy(signedIn = false), wallet.copy(seconds = null), wallet.copy(prices = emptyMap()),
            wallet.copy(salesEnabled = false), wallet.copy(checkoutPending = true))) {
            assertFalse(blocked.canBuy(pack, salesBuild = true, sessionBusy = false))
        }
    }

    @Test fun pendingAndDuplicateReceiptsNeverGrantTimeOrSuppressAnotherCompletedOrder() {
        val bought = receipt()
        val batch = timeReceipts(owner, listOf(
            receipt(token = "pending-payment", state = ReceiptState.PENDING), bought, bought))
        assertTrue(batch.pending)
        val request = batch.orders.single()
        assertEquals("purchase", request.op)
        val body = JSONObject(request.body)
        assertEquals(2, body.length())
        assertEquals("time_60m", body.getString("productId"))
        assertEquals("example-receipt", body.getString("purchaseToken"))
        assertFalse(request.toString().contains("example-receipt"))
    }

    @Test fun skipSubscriptionsMalformedOrdersAndPurchasesBelongingToOtherAccounts() {
        val rejected = listOf(receipt(ownerId = null), receipt(ownerId = other),
            receipt(state = ReceiptState.UNKNOWN), receipt(quantity = 2), receipt(token = "bad token"),
            receipt(product = "remove_ads"), receipt(product = "not_a_pack"))
        assertTrue(timeReceipts(owner, rejected).orders.isEmpty())
        assertTrue(timeReceipts(null, listOf(receipt())).orders.isEmpty())
        assertTrue(timeReceipts(owner, listOf(receipt(ownerId = other))).unresolved)
        assertFalse(timeReceipts(owner, listOf(receipt(product = "remove_ads"))).unresolved)
    }

    @Test fun usageWhitelistsOperationsAndSendsOnlyTheMatchingFields() {
        val image = JSONObject(requireNotNull(WalletRequest.usage("image/finish", usageId, false)).body)
        assertEquals(usageId, image.getString("id"))
        assertFalse(image.getBoolean("saved"))
        assertEquals(2, image.length())
        val pulse = JSONObject(requireNotNull(WalletRequest.usage("comic/pulse", usageId, true)).body)
        assertTrue(pulse.getBoolean("active"))
        assertEquals(2, pulse.length())
        val end = JSONObject(requireNotNull(WalletRequest.usage("comic/end", usageId, true)).body)
        assertEquals(1, end.length())
        assertEquals(usageId, end.getString("id"))
        assertNull(WalletRequest.usage("delete", usageId, false))
        assertNull(WalletRequest.usage("../purchase", usageId, false))
        assertNull(WalletRequest.usage("comic/pulse", "private text", true))
        assertNull(WalletRequest.usage("image/finish", usageId.replace("-477e-", "-177e-"), true))
        assertEquals("{}", WalletRequest.balance.body)
        assertEquals("{}", WalletRequest.delete.body)
    }

    @Test fun onlyStrictCompleteResponsesFromTheSameAccountMayChangeBalances() {
        val json = JSONObject().put("accountId", owner).put("seconds", 600).put("images", 5)
            .put("salesEnabled", false)
        val initial = requireNotNull(parseWalletBalance(json.toString(), null))
        assertEquals(600L, initial.seconds)
        assertEquals(5, initial.images)
        assertFalse(initial.salesEnabled)
        assertNotNull(parseWalletBalance(json.put("seconds", 0).put("images", 0).toString(), owner))
        assertNull(parseWalletBalance(json.toString(), other))
        for ((key, value) in listOf("accountId" to "", "accountId" to "user@example.invalid",
            "seconds" to -1, "seconds" to 0.5, "seconds" to "600", "images" to 6,
            "images" to -1, "images" to "3", "salesEnabled" to "true", "audioActive" to "true")) {
            assertNull(parseWalletBalance(JSONObject(json.toString()).put(key, value).toString(), owner))
        }
        assertNull(parseWalletBalance("{}", null))
        assertNull(parseWalletBalance("broken", null))
    }

    @Test fun distinguishUnknownBalancesFromExhaustedBalancesAndShowPartialMinutes() {
        val initial = WalletState(signedIn = true)
        assertEquals("확인 필요", initial.remainingTime)
        assertEquals("확인 필요", initial.remainingImages)
        assertEquals("0초", initial.copy(seconds = 0).remainingTime)
        assertEquals("59초", initial.copy(seconds = 59).remainingTime)
        assertEquals("10분", initial.copy(seconds = 600).remainingTime)
        assertEquals("3시간 1분 2초", initial.copy(seconds = 10_862).remainingTime)
        assertEquals("0 / 5장", initial.copy(images = 0).remainingImages)
        assertEquals("5 / 5장", initial.copy(images = 5).remainingImages)
    }

    @Test fun transientErrorsCannotLeaveCheckoutEnabledOrShowStaleTime() {
        val loaded = WalletState(signedIn = true, accountId = owner, seconds = 600, images = 5,
            salesEnabled = true)
        val offline = loaded.failed(503)
        assertEquals(owner, offline.accountId)
        assertNull(offline.seconds)
        assertNull(offline.images)
        assertFalse(offline.salesEnabled)
        assertNotNull(offline.message)
        assertEquals(0L, loaded.failed(402).seconds)
        assertEquals(0, loaded.failed(429).images)
    }

    @Test fun independentQuotaFailuresDoNotBlockTheOtherTranslationMode() {
        val loaded = WalletState(signedIn = true, accountId = owner, seconds = 300, images = 4)
        assertEquals(4, loaded.failed(402).images)
        assertEquals(300L, loaded.failed(429).seconds)
    }

    @Test fun failedConfirmationClearsTheOldCheckoutNotice() {
        val loaded = WalletState(signedIn = true, accountId = owner, billingMessage = "checking")
        assertNull(loaded.failed(503).billingMessage)
    }

    private fun receipt(
        ownerId: String? = owner, product: String = "time_60m", token: String = "example-receipt",
        quantity: Int = 1, state: ReceiptState = ReceiptState.PURCHASED
    ) = TimeReceipt(product, token, ownerId, quantity, state)
}
