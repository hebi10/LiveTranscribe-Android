package com.charles.livecaptionn.monetization

import android.app.Activity
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import com.charles.livecaptionn.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Uses the existing Play connection. SUBS receipts always stay with SubscriptionController. */
internal class TimeBilling(private val ledger: WalletLedger, private val scope: CoroutineScope) {
    private val mutable = ledger.mutable
    private val restorations = Mutex()
    private var client: BillingClient? = null
    private var launched = false
    private var connectionRevision = 0L
    val ready get() = client?.isReady == true

    fun bind(billing: BillingClient) {
        client = billing
    }

    fun unbind(billing: BillingClient) {
        if (client !== billing) return
        client = null
        connectionRevision++
        unavailable()
    }

    private fun unavailable() {
        if (mutable.value.demo || !mutable.value.signedIn) return
        // Losing Play connectivity cannot resolve a pending order or invalidate server credit.
        mutable.value = mutable.value.copy(prices = emptyMap(),
            billingMessage = "Google Play 연결을 확인한 뒤 ‘잔액과 구매 내역 다시 확인’을 눌러 주세요.")
    }

    fun accountChanged() {
        launched = false
    }

    fun onPurchasesUpdated(result: BillingResult, purchases: List<Purchase>): Boolean {
        if (mutable.value.demo) return purchases.none { AdPlacementPolicy.PRODUCT_ID in it.products }
        val relevant = purchases.filter { purchase -> purchase.products.any { TimePack.find(it) != null } }
        if (relevant.isEmpty() && (!launched || purchases.isNotEmpty())) return false
        launched = false
        val feedback = when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> null
            BillingClient.BillingResponseCode.USER_CANCELED -> "결제를 취소했습니다."
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> "이미 결제한 시간권을 확인합니다."
            else -> "결제를 완료하지 못했습니다. 구매 내역을 다시 확인해 주세요."
        }
        val delivered = if (result.responseCode == BillingClient.BillingResponseCode.OK) relevant else emptyList()
        scope.launch { restore(delivered, feedback) }
        return purchases.none { AdPlacementPolicy.PRODUCT_ID in it.products }
    }

    /** Play returns unconsumed INAPP tokens after an interrupted payment, even if new sales are off. */
    suspend fun restore(delivered: List<Purchase> = emptyList(), feedback: String? = null) {
        if (mutable.value.demo) return
        val owner = mutable.value.accountId ?: return
        val session = ledger.generation
        val billing = client
        val revision = connectionRevision
        fun current() = ledger.generation == session && billing === client && revision == connectionRevision
        restorations.withLock {
            if (!current()) return
            if (delivered.isEmpty() && !ready) {
                unavailable()
                return
            }
            mutable.value = mutable.value.copy(prices = emptyMap(), checkoutPending = true,
                billingMessage = "Google Play 구매 내역을 확인하고 있습니다.")
            try {
                val queried = if (billing?.isReady == true) withTimeoutOrNull(12_000L) {
                    billing.queryPurchasesAsync(QueryPurchasesParams.newBuilder()
                        .setProductType(BillingClient.ProductType.INAPP).build())
                }?.takeIf { it.billingResult.responseCode == BillingClient.BillingResponseCode.OK } else null
                if (!current()) return
                val batch = timeReceipts(owner, (delivered + queried?.purchasesList.orEmpty()).mapNotNull {
                    it.toTimeReceipt()
                })
                var verified = true
                for (order in batch.orders) {
                    if (!current()) return
                    if (!ledger.execute(order)) verified = false
                }
                if (!current()) return
                val blocked = batch.pending || batch.unresolved || !verified
                val selling = BuildConfig.TIME_SALES_ENABLED && mutable.value.salesEnabled
                val offers = if (!blocked && selling && queried != null && billing != null)
                    billing.offers(TimePack.entries) else emptyMap()
                if (!current()) return
                val notice = when {
                    !verified -> "충전 확인이 지연되고 있습니다. 다시 결제하지 말고 구매 내역을 확인해 주세요."
                    batch.unresolved -> "확인하지 못한 시간권이 있습니다. 결제한 Google 계정으로 로그인해 주세요."
                    batch.pending -> "결제 대기 중입니다. Google Play에서 완료되면 시간을 반영합니다."
                    batch.orders.isNotEmpty() -> "구매 내역을 확인하고 남은 시간을 갱신했습니다."
                    queried == null -> "Google Play 구매 내역을 확인하지 못했습니다. 잠시 후 다시 확인해 주세요."
                    feedback != null -> feedback
                    selling && offers.size != TimePack.entries.size -> "가격을 확인한 시간권만 구매할 수 있습니다."
                    else -> null
                }
                mutable.value = mutable.value.copy(checkoutPending = blocked,
                    prices = offers.mapValues { it.value.choice.formattedPrice }, billingMessage = notice)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current()) mutable.value = mutable.value.copy(prices = emptyMap(),
                    checkoutPending = false, billingMessage = "Google Play 구매 내역을 다시 확인해 주세요.")
            }
        }
    }

    suspend fun purchase(activity: Activity, pack: TimePack, sessionBusy: () -> Boolean) {
        if (mutable.value.demo) return
        val billing = client?.takeIf { it.isReady } ?: return unavailable()
        val initial = mutable.value
        val owner = initial.accountId ?: return
        if (!initial.canBuy(pack, BuildConfig.TIME_SALES_ENABLED, sessionBusy())) return
        val session = ledger.generation
        mutable.value = initial.copy(busy = true, billingMessage = "가격을 다시 확인하고 있습니다.")
        try {
            if (!ledger.execute(WalletRequest.balance) || session != ledger.generation) return
            val offer = billing.offers(listOf(pack))[pack]
            if (session != ledger.generation) return
            if (offer == null || offer.choice.formattedPrice != initial.prices[pack]) {
                mutable.value = mutable.value.copy(prices = emptyMap(),
                    billingMessage = "Google Play 가격이 변경되었거나 확인되지 않았습니다. 다시 확인해 주세요.")
                return
            }
            if (billing !== client) return
            if (!billing.isReady) return unavailable()
            if (activity.isDestroyed || activity.isFinishing ||
                !mutable.value.copy(busy = false).canBuy(pack, BuildConfig.TIME_SALES_ENABLED, sessionBusy())) return
            val details = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(offer.product)
            offer.choice.offerToken?.takeIf { it.isNotBlank() }?.let { details.setOfferToken(it) }
            val params = BillingFlowParams.newBuilder().setObfuscatedAccountId(owner)
                .setProductDetailsParamsList(listOf(details.build())).build()
            launched = true
            mutable.value = mutable.value.copy(checkoutPending = true, billingMessage = "결제 결과를 기다리고 있습니다.")
            val result = billing.launchBillingFlow(activity, params)
            if (result.responseCode != BillingClient.BillingResponseCode.OK && launched) {
                onPurchasesUpdated(result, emptyList())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (session == ledger.generation) {
                launched = false
                mutable.value = mutable.value.copy(checkoutPending = false, prices = emptyMap(),
                    billingMessage = "Google Play 결제창을 열지 못했습니다. 다시 확인해 주세요.")
            }
        } finally {
            if (session == ledger.generation) mutable.value = mutable.value.copy(busy = false)
        }
    }

    private class Offer(val product: ProductDetails, val choice: ProductDetails.OneTimePurchaseOfferDetails)

    // Re-query at checkout. Never persist ProductDetails or charge an unverified fallback price.
    private suspend fun BillingClient.offers(packs: List<TimePack>): Map<TimePack, Offer> {
        val params = QueryProductDetailsParams.newBuilder().setProductList(packs.map {
            QueryProductDetailsParams.Product.newBuilder().setProductId(it.productId)
                .setProductType(BillingClient.ProductType.INAPP).build()
        }).build()
        val result = withTimeoutOrNull(12_000L) { queryProductDetails(params) } ?: return emptyMap()
        if (result.billingResult.responseCode != BillingClient.BillingResponseCode.OK) return emptyMap()
        return result.productDetailsList.orEmpty().mapNotNull { product ->
            val pack = TimePack.find(product.productId) ?: return@mapNotNull null
            if (pack !in packs || product.productType != BillingClient.ProductType.INAPP) return@mapNotNull null
            val options = product.oneTimePurchaseOfferDetailsList ?: listOfNotNull(product.oneTimePurchaseOfferDetails)
            val choice = options.singleOrNull {
                it.rentalDetails == null && it.preorderDetails == null && it.formattedPrice.isNotBlank() &&
                    pack.matches(it.priceCurrencyCode, it.priceAmountMicros)
            } ?: return@mapNotNull null
            pack to Offer(product, choice)
        }.toMap()
    }

    private fun Purchase.toTimeReceipt(): TimeReceipt? {
        val product = products.singleOrNull() ?: return null
        if (TimePack.find(product) == null) return null
        val state = when (purchaseState) {
            Purchase.PurchaseState.PURCHASED -> ReceiptState.PURCHASED
            Purchase.PurchaseState.PENDING -> ReceiptState.PENDING
            else -> ReceiptState.UNKNOWN
        }
        return TimeReceipt(product, purchaseToken, accountIdentifiers?.obfuscatedAccountId, quantity, state)
    }
}
