package com.charles.livecaptionn.monetization

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletLedgerTest {
    private val owner = "a".repeat(64)

    @Test fun disconnectedPlayInvalidatesPricesWithoutLosingPendingCheckoutOrBalance() = runTest {
        for (pending in listOf(true, false)) {
            val ledger = WalletLedger({ error("No login request") }) { _, _ -> error("No purchase request") }
            val pack = TimePack.HALF_HOUR
            ledger.mutable.value = WalletState(signedIn = true, accountId = owner, seconds = 600,
                images = 5, prices = mapOf(pack to "₩3,000"), salesEnabled = true, checkoutPending = pending)
            TimeBilling(ledger, this).restore()
            val state = ledger.mutable.value
            assertEquals(pending, state.checkoutPending)
            assertEquals(600L, state.seconds)
            assertEquals(5, state.images)
            assertTrue(state.prices.isEmpty())
            assertFalse(state.canBuy(pack, salesBuild = true, sessionBusy = false))
            assertTrue(state.billingMessage.orEmpty().contains("잔액과 구매 내역 다시 확인"))
        }
    }

    @Test fun closingAudioRefreshesAgainOnlyWhileTheRelayIsSettling() = runTest {
        var calls = 0
        val ledger = WalletLedger({ "identity" }) { _, _ ->
            calls++
            when (calls) {
                1, 2 -> reply(600, audioActive = true)
                else -> reply(598)
            }
        }
        ledger.changeAccount(true)
        ledger.refreshAfterAudio { true }
        assertEquals(598L, ledger.mutable.value.seconds)
        assertEquals(3, calls)
        ledger.refreshAfterAudio { true }
        assertEquals(4, calls)
    }

    @Test fun audioSettlementDoesNotPollForeverOrPublishAnUnconfirmedBalance() = runTest {
        var calls = 0
        val ledger = WalletLedger({ "identity" }) { _, _ ->
            calls++
            reply(600, audioActive = true)
        }
        ledger.changeAccount(true)
        ledger.refreshAfterAudio { true }
        assertTrue(calls in 2..5)
        assertNull(ledger.mutable.value.seconds)
        assertFalse(ledger.mutable.value.message.isNullOrBlank())
    }

    @Test fun aReplacementSessionInvalidatesEvenAnInFlightClosingBalance() = runTest {
        var current = true
        val ledger = WalletLedger({ "identity" }) { _, _ ->
            current = false
            reply(598)
        }
        ledger.changeAccount(true)
        ledger.refreshAfterAudio { current }
        assertNull(ledger.mutable.value.seconds)
    }

    @Test fun closingRefreshNeverFollowsAnAccountSwitchDuringBackoff() = runTest {
        var calls = 0
        val ledger = WalletLedger({ "identity" }) { _, _ ->
            calls++
            reply(600, audioActive = true)
        }
        ledger.changeAccount(true)
        val closing = async { ledger.refreshAfterAudio { true } }
        testScheduler.runCurrent()
        ledger.changeAccount(false)
        ledger.changeAccount(true)
        closing.await()
        assertEquals(1, calls)
        assertNull(ledger.mutable.value.seconds)
    }

    @Test fun ignoreLateResponseAfterSignOutEvenWhenSameUserSignsBackIn() = runBlocking {
        val sent = CompletableDeferred<Unit>()
        val late = CompletableDeferred<WalletReply>()
        val ledger = WalletLedger({ "first" }) { _, _ ->
            sent.complete(Unit)
            late.await()
        }
        ledger.changeAccount(true)
        val attempt = async { ledger.execute(WalletRequest.balance) }
        sent.await()
        ledger.changeAccount(false)
        ledger.changeAccount(true)
        late.complete(reply(1_800))
        assertFalse(attempt.await())
        assertNull(ledger.mutable.value.accountId)
        assertNull(ledger.mutable.value.seconds)
        assertFalse(ledger.mutable.value.salesEnabled)
    }

    @Test fun rejectMutationBeforeBalanceAndOnlyApplyTheServerPurchaseResult() = runBlocking {
        val requests = mutableListOf<String>()
        val ledger = WalletLedger({ "identity" }) { _, request ->
            requests += request.op
            reply(if (request.op == "balance") 30 else 1_721)
        }
        val order = WalletRequest.purchase(TimePack.HALF_HOUR, "example-receipt")
        assertFalse(ledger.execute(WalletRequest.balance))
        ledger.changeAccount(true)
        assertFalse(ledger.execute(order))
        assertTrue(requests.isEmpty())
        assertTrue(ledger.execute(WalletRequest.balance))
        assertTrue(ledger.execute(order))
        assertEquals(1_721L, ledger.mutable.value.seconds)
        assertEquals(2, ledger.mutable.value.images)
        ledger.changeAccount(false)
        assertNull(ledger.mutable.value.seconds)
        assertNull(ledger.mutable.value.accountId)
        assertEquals(listOf("balance", "purchase"), requests)
    }

    @Test fun delayedReceiptRechecksBalanceWithoutCreditingOrEnablingAnotherSale() = runBlocking {
        val sent = mutableListOf<String>()
        val ledger = WalletLedger({ "identity" }) { _, request ->
            sent += request.op
            if (request.op == "purchase") WalletReply(503)
            else reply(if (sent.size == 1) 600 else 578)
        }
        ledger.changeAccount(true)
        assertTrue(ledger.execute(WalletRequest.balance))
        ledger.mutable.value = ledger.mutable.value.copy(checkoutPending = true)
        val order = WalletRequest.purchase(TimePack.HALF_HOUR, "example-receipt")
        assertFalse(ledger.execute(order))
        assertEquals(listOf("balance", "purchase", "balance"), sent)
        val state = ledger.mutable.value
        assertEquals(578L, state.seconds)
        assertEquals(2, state.images)
        assertNull(state.message)
        assertTrue(state.checkoutPending)
        assertFalse(state.canBuy(TimePack.HALF_HOUR, salesBuild = true, sessionBusy = false))
    }

    @Test fun failedReceiptAndUnavailableBalanceDoNotShowOldTimeOrLoop() = runBlocking {
        val sent = mutableListOf<String>()
        val ledger = WalletLedger({ "identity" }) { _, request ->
            sent += request.op
            if (sent.size == 1) reply(600) else WalletReply(503)
        }
        ledger.changeAccount(true)
        assertTrue(ledger.execute(WalletRequest.balance))
        assertFalse(ledger.execute(WalletRequest.purchase(TimePack.HALF_HOUR, "example-receipt")))
        assertEquals(listOf("balance", "purchase", "balance"), sent)
        assertNull(ledger.mutable.value.seconds)
        assertFalse(ledger.mutable.value.salesEnabled)
    }

    @Test fun refreshExpiredTokenOnceButDoNotRepeatDeleteOrOtherFailures() = runBlocking {
        val sent = mutableListOf<String>()
        val ledger = WalletLedger({ refresh -> if (refresh) "fresh" else "stale" }) { bearer, request ->
            sent += "${request.op}/$bearer"
            when {
                request.op == "delete" -> WalletReply(401)
                bearer == "stale" -> WalletReply(401)
                else -> reply(123)
            }
        }
        ledger.changeAccount(true)
        assertTrue(ledger.execute(WalletRequest.balance))
        assertFalse(ledger.execute(WalletRequest.delete))
        assertEquals(listOf("balance/stale", "balance/fresh", "delete/fresh"), sent)
        assertNull(ledger.mutable.value.seconds)
    }

    @Test fun unauthenticatedOrForeignResponseNeverUnlocksTheWallet() = runBlocking {
        var token: String? = null
        var response = reply(45)
        val ledger = WalletLedger({ token }) { _, _ -> response }
        ledger.changeAccount(true)
        assertFalse(ledger.execute(WalletRequest.balance))
        token = "identity"
        assertTrue(ledger.execute(WalletRequest.balance))
        response = reply(9_999, "c".repeat(64))
        assertFalse(ledger.execute(WalletRequest.balance))
        assertEquals(owner, ledger.mutable.value.accountId)
        assertFalse(ledger.mutable.value.salesEnabled)
        assertNull(ledger.mutable.value.seconds)
    }

    private fun reply(seconds: Int, accountId: String = owner, audioActive: Boolean = false) =
        WalletReply(200, JSONObject().put("seconds", seconds).put("images", 2)
            .apply { if (audioActive) put("audioActive", true) }
            .put("salesEnabled", true).put("accountId", accountId).toString())
}
