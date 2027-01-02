package com.charles.livecaptionn.monetization

import com.charles.livecaptionn.cloud.TranslationAccount
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletDemoTest {
    private val code = "Az29".repeat(8)
    private val owner = "a".repeat(64)
    private val pulse = "12345678-1234-4222-a000-0123456789ab"

    private fun reply(seconds: Int = 3600, sales: Boolean = false, account: String = owner) =
        WalletReply(200, JSONObject().put("accountId", account).put("seconds", seconds)
            .put("images", 5).put("salesEnabled", sales).toString())

    private fun loggedOut(post: suspend (String, WalletRequest) -> WalletReply) =
        WalletLedger({ error("Demo must never ask Firebase for an ID token") }, post)
            .apply { changeAccount(false) }

    @Test fun requireExactAsciiCodeAndAnExplicitlyNonSellingServerBalance() = runTest {
        val noPost = loggedOut { _, _ -> error("Malformed codes must stay on the device") }
        for (bad in listOf("", code.drop(1), code + "A", " " + code.drop(1),
            code.drop(1) + "-", code.drop(1) + "가", code.drop(1) + "\n")) {
            assertFalse(noPost.signInDemo(bad))
        }
        for (bad in listOf(WalletReply(401), WalletReply(429), WalletReply(503),
                WalletReply(200, "{}"), reply(sales = true), reply(account = "short"))) {
            val ledger = loggedOut { _, _ -> bad }
            assertFalse(ledger.signInDemo(code))
            assertFalse(ledger.mutable.value.signedIn)
            assertFalse(ledger.mutable.value.busy)
            assertNull(ledger.accessToken())
            assertFalse(ledger.mutable.value.toString().contains(code))
        }
    }

    @Test fun demoUsesOnlyTheVerifiedBearerForCaptionsComicsAndImageSavesUntilSignOut() = runTest {
        val requests = mutableListOf<String>()
        val ledger = loggedOut { token, request ->
            assertTrue(token == "review-v1." + code)
            assertFalse(request.body.contains(code))
            requests += request.op
            reply(3600 - requests.size)
        }
        assertTrue(ledger.signInDemo(code))
        val state = ledger.mutable.value
        assertTrue(state.demo && state.signedIn)
        assertEquals(3599L, state.seconds)
        assertFalse(state.toString().contains(code))
        val account = TranslationAccount({ ledger.mutable.value.accountId }, { ledger.accessToken() })
        assertTrue(account.bearer() == "Bearer review-v1." + code)
        for (op in listOf("comic/pulse", "comic/end", "image/finish")) {
            assertTrue(ledger.execute(checkNotNull(WalletRequest.usage(op, pulse, true))))
        }
        assertEquals(listOf("balance", "comic/pulse", "comic/end", "image/finish"), requests)
        ledger.changeAccount(false)
        assertFalse(account.valid)
        assertNull(ledger.accessToken())
        assertFalse(ledger.mutable.value.demo)
        assertFalse(ledger.execute(WalletRequest.balance))
    }

    @Test fun demoCannotPurchaseRestoreOrDeleteEvenIfAnOldPlayCallbackArrives() = runTest {
        val ledger = loggedOut { _, request ->
            assertTrue(request === WalletRequest.balance)
            reply()
        }
        assertTrue(ledger.signInDemo(code))
        val pack = TimePack.HALF_HOUR
        val state = ledger.mutable.value
        assertFalse(state.copy(salesEnabled = true, prices = mapOf(pack to "₩3,000"))
            .canBuy(pack, salesBuild = true, sessionBusy = false))
        assertFalse(ledger.execute(WalletRequest.delete))
        assertFalse(ledger.execute(WalletRequest.purchase(pack, "example-receipt")))
        TimeBilling(ledger, this).restore()
        assertEquals(state, ledger.mutable.value)
    }

    @Test fun revokedDemoDoesNotRefreshWithFirebaseOrAcceptSales() = runTest {
        for (invalid in listOf(WalletReply(401), WalletReply(403), reply(sales = true))) {
            var count = 0
            val ledger = loggedOut { _, _ -> if (++count == 1) reply() else invalid }
            assertTrue(ledger.signInDemo(code))
            assertFalse(ledger.execute(WalletRequest.balance))
            assertEquals(2, count)
            assertFalse(ledger.mutable.value.signedIn)
            assertNull(ledger.accessToken())
        }
    }

    @Test fun aLateDemoReplyCannotReplaceGoogleOrStartAnotherLogin() = runTest {
        val delayed = CompletableDeferred<WalletReply>()
        val ledger = WalletLedger({ "firebase" }) { _, _ -> delayed.await() }
        ledger.changeAccount(false)
        val login = async { ledger.signInDemo(code) }
        testScheduler.runCurrent()
        assertTrue(ledger.mutable.value.busy)
        assertFalse(ledger.mutable.value.signedIn)
        assertNull(ledger.accessToken())
        assertFalse(ledger.signInDemo(code))
        ledger.changeAccount(true)
        delayed.complete(reply())
        assertFalse(login.await())
        assertFalse(ledger.signInDemo(code))
        assertFalse(ledger.mutable.value.demo)
        assertNull(ledger.mutable.value.accountId)
        assertTrue(ledger.accessToken() == "firebase")
    }
}
