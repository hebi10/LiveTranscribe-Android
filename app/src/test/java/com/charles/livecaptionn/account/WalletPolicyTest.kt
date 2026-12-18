package com.charles.livecaptionn.account

import com.charles.livecaptionn.monetization.TimeProduct
import com.charles.livecaptionn.monetization.TimeReceipt
import com.charles.livecaptionn.monetization.walletRequestHash
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class WalletPolicyTest {
    @Test fun loginWorksWithoutTheWalletOnlyOnConfiguredReleaseBuilds() {
        fun access(debug: Boolean = false, appId: String = "app", project: String = "project",
            key: String = "key", client: String = "client", origin: String = "https://example.invalid",
            integrity: Long = 1) = accountAccess(debug, appId, project, key, client, origin, integrity)
        assertEquals(AccountAccess.DISABLED, access(debug = true))
        assertEquals(AccountAccess.DISABLED, access(appId = ""))
        assertEquals(AccountAccess.DISABLED, access(project = ""))
        assertEquals(AccountAccess.DISABLED, access(key = " "))
        assertEquals(AccountAccess.DISABLED, access(client = ""))
        assertEquals(AccountAccess.LOGIN_ONLY, access(origin = ""))
        assertEquals(AccountAccess.LOGIN_ONLY, access(origin = "http://example.invalid"))
        assertEquals(AccountAccess.LOGIN_ONLY, access(integrity = 0))
        assertEquals(AccountAccess.LOGIN_ONLY, access(origin = "", integrity = 0))
        assertEquals(AccountAccess.WALLET, access())
        val stale = AccountState(configured = true, signedIn = true, remainingSeconds = 50,
            prices = mapOf(30 to "1,500원"))
        assertFalse(stale.canStart)
        assertFalse(stale.canCheckout)
        val ready = stale.copy(walletConfigured = true)
        assertTrue(ready.canCheckout)
        assertFalse(ready.copy(signedIn = false).canCheckout)
        assertFalse(ready.copy(deletionRequested = true).canCheckout)
        assertFalse(ready.copy(remainingSeconds = null).canCheckout)
        assertTrue(ready.copy(remainingSeconds = 0L).canCheckout)
    }

    @Test fun prepareBindsOnlyTheSelectedCatalogProduct() {
        for (product in TimeProduct.catalog) {
            val body = prepareBody(product).toString()
            assertEquals("""{"productId":"lt_minutes_${product.minutes}"}""", body)
            assertNotEquals(walletRequestHash("/v1/prepare", "{}".toByteArray()),
                walletRequestHash("/v1/prepare", body.toByteArray()))
        }
    }

    @Test fun exactKrwPricesForSixteenProductsOnly() {
        assertEquals(16, TimeProduct.catalog.size)
        for (minutes in 0..190) {
            val product = TimeProduct.catalog.singleOrNull { it.id == "lt_minutes_$minutes" }
            if (minutes < 30 || minutes > 180 || minutes % 10 != 0) {
                assertNull(product)
                continue
            }
            val micros = minutes / 10 * 500_000_000L
            assertTrue(product!!.accepts("KRW", micros))
            assertFalse(product.accepts("USD", micros))
            assertFalse(product.accepts("KRW", micros + 1))
        }
    }

    @Test fun emptyUnknownAndSuspendedBalancesCannotStart() {
        val ready = AccountState(configured = true, walletConfigured = true, signedIn = true, remainingSeconds = 1)
        assertTrue(ready.canStart)
        assertFalse(ready.copy(configured = false).canStart)
        assertFalse(ready.copy(remainingSeconds = 0).canStart)
        assertFalse(ready.copy(remainingSeconds = null).canStart)
        assertFalse(ready.copy(signedIn = false).canStart)
        assertFalse(ready.copy(deletionRequested = true).canStart)
        assertFalse(ready.copy(busy = true).canStart)
        assertFalse(ready.copy(checkoutOpen = true).canStart)
        assertEquals("17분 30초", durationLabel(1800L - 750))
        assertEquals("57분 30초", durationLabel(1800L - 750 + 2400))
    }

    @Test fun ordinaryRefreshCannotUnlockCheckoutEvenIfItWasQueuedBeforeLaunch() {
        val queue = WalletRefreshQueue()
        val open = AccountState(configured = true, walletConfigured = true, signedIn = true,
            remainingSeconds = 1800, checkoutOpen = true, prices = mapOf(30 to "1,500원"))
        assertFalse(open.canCheckout)
        assertFalse(queue.request(open.copy(busy = true, checkoutOpen = false), resolveCheckout = false))
        assertFalse(queue.request(open, resolveCheckout = requireNotNull(queue.take())))
        assertFalse(queue.request(open, resolveCheckout = false))
        assertTrue(queue.request(open, resolveCheckout = true))
        assertNull(queue.take())
    }

    @Test fun aPlayResultDuringLaunchSurvivesQueuedLifecycleRefreshes() {
        val queue = WalletRefreshQueue()
        val launching = AccountState(busy = true)
        for (event in listOf(false, true, false)) {
            assertFalse(queue.request(launching, resolveCheckout = event))
        }
        val open = launching.copy(busy = false, checkoutOpen = true)
        assertTrue(queue.request(open, resolveCheckout = requireNotNull(queue.take())))
        assertNull(queue.take())
        assertTrue(queue.request(open.copy(checkoutOpen = false), resolveCheckout = false))
    }

    @Test fun delayedCreditAllowsOnlyPreviouslyConfirmedTime() {
        val confirmed = AccountState(configured = true, walletConfigured = true, signedIn = true, remainingSeconds = 25L,
            prices = mapOf(30 to "1,500원"), history = listOf(TimeEntry("debit", -15L, 1L)))
        for (error in listOf(WalletFailure(409), WalletFailure(429), WalletFailure(503),
            java.net.SocketTimeoutException(), java.net.UnknownHostException())) {
            val waiting = confirmed.pendingCredit(error)
            assertTrue(waiting.canStart)
            assertEquals(confirmed.remainingSeconds, waiting.remainingSeconds)
            assertEquals(confirmed.history, waiting.history)
            assertTrue(waiting.prices.isEmpty())
            assertFalse(waiting.message.isNullOrBlank())
            assertFalse(confirmed.copy(remainingSeconds = 0L).pendingCredit(error).canStart)
            assertFalse(confirmed.copy(remainingSeconds = null).pendingCredit(error).canStart)
            assertFalse(confirmed.copy(deletionRequested = true).pendingCredit(error).canStart)
        }
    }

    @Test fun rejectedCreditAndCancelledRequestsStillFailClosed() {
        val confirmed = AccountState(configured = true, walletConfigured = true, signedIn = true, remainingSeconds = 25L)
        for (failure in listOf(WalletFailure(400), WalletFailure(401), WalletFailure(403),
            IllegalArgumentException(), javax.net.ssl.SSLHandshakeException("failed"),
            kotlinx.coroutines.CancellationException("cancelled"))) {
            assertSame(failure, assertThrows(Exception::class.java) { confirmed.pendingCredit(failure) })
        }
    }

    @Test fun onlyValidatedServerStateIsAccepted() {
        val valid = JSONObject().put("accountId", "a".repeat(64))
            .put("balanceSeconds", 1800).put("deletionRequested", false)
        assertEquals(1800L, walletSnapshot(valid).seconds)
        assertThrows(IllegalArgumentException::class.java) {
            walletSnapshot(valid.put("balanceSeconds", -1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            walletSnapshot(valid.put("balanceSeconds", 1.2))
        }
        assertThrows(IllegalArgumentException::class.java) {
            walletSnapshot(valid.put("balanceSeconds", 10).put("accountId", "abc"))
        }
    }

    @Test fun proofBindsTheExactBodyAndWalletRoute() {
        val expected = MessageDigest.getInstance("SHA-256")
            .digest("livetranscribe-wallet-v1\nPOST\n/v1/credit\n{}".toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(expected, walletRequestHash("/v1/credit", "{}".toByteArray()))
        assertNotEquals(expected, walletRequestHash("/v1/credit", "{ }".toByteArray()))
        assertNotEquals(expected, walletRequestHash("/v1/ticket", "{}".toByteArray()))
        assertThrows(IllegalArgumentException::class.java) {
            walletRequestHash("/verify", byteArrayOf())
        }
    }

    @Test fun doNotSubmitPendingOrDifferentAccountsPurchases() {
        val own = TimeReceipt("lt_minutes_30", "receipt", "mine", true)
        val pending = TimeReceipt("lt_minutes_30", "pending", "mine", false)
        val foreign = TimeReceipt("lt_minutes_40", "other", "another", true)
        val unidentified = TimeReceipt("lt_minutes_40", "stray", null, true)
        assertEquals(ReceiptAction.VERIFY, own.action("mine"))
        assertEquals(ReceiptAction.WAIT, pending.action("mine"))
        assertEquals(ReceiptAction.OTHER_ACCOUNT, foreign.action("mine"))
        assertEquals(ReceiptAction.OTHER_ACCOUNT, unidentified.action("mine"))
        assertEquals(ReceiptAction.OTHER_ACCOUNT, own.action("another"))
    }
}
