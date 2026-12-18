package com.charles.livecaptionn.monetization

import android.app.Activity
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal class TimeProduct private constructor(val minutes: Int) {
    val id = "lt_minutes_$minutes"
    fun accepts(currency: String, micros: Long) =
        currency == "KRW" && micros == minutes * 50_000_000L

    companion object {
        val catalog = (30..180 step 10).map { TimeProduct(it) }
    }
}

internal class TimeReceipt(val productId: String, val token: String, val owner: String?, val purchased: Boolean)

/** Shares the activity's Play client. Only the server grants time and consumes one-time purchases. */
internal class TimeBilling(private val client: BillingClient) {
    var onChanged: ((purchaseResult: Boolean) -> Unit)? = null
    private var closed = false
    private val ready get() = !closed && client.isReady

    fun close() {
        closed = true
        onChanged = null
    }

    suspend fun outstanding(): List<TimeReceipt>? = withTimeoutOrNull(12_000L) {
        if (!ready) return@withTimeoutOrNull null
        suspendCancellableCoroutine<List<TimeReceipt>?> { cont ->
            client.queryPurchasesAsync(
                QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
            ) { result, items ->
                if (!cont.isActive) return@queryPurchasesAsync
                if (closed || result.responseCode != BillingClient.BillingResponseCode.OK) {
                    cont.resume(null)
                } else {
                    cont.resume(items.mapNotNull { purchase ->
                        val id = purchase.products.singleOrNull() ?: return@mapNotNull null
                        if (TimeProduct.catalog.none { it.id == id }) return@mapNotNull null
                        TimeReceipt(id, purchase.purchaseToken, purchase.accountIdentifiers?.obfuscatedAccountId,
                            purchase.quantity == 1 && purchase.purchaseState == Purchase.PurchaseState.PURCHASED)
                    })
                }
            }
        }
    }

    private suspend fun offers(): List<ProductDetails> = withTimeoutOrNull(12_000L) {
        if (!ready) return@withTimeoutOrNull emptyList<ProductDetails>()
        val request = QueryProductDetailsParams.newBuilder().setProductList(TimeProduct.catalog.map {
            QueryProductDetailsParams.Product.newBuilder().setProductId(it.id)
                .setProductType(BillingClient.ProductType.INAPP).build()
        }).build()
        suspendCancellableCoroutine<List<ProductDetails>> { cont ->
            client.queryProductDetailsAsync(request) { result, details ->
                if (cont.isActive) {
                    cont.resume(if (closed || result.responseCode != BillingClient.BillingResponseCode.OK)
                        emptyList() else details.productDetailsList)
                }
            }
        }
    }.orEmpty()

    private fun ProductDetails.validOffer(): ProductDetails.OneTimePurchaseOfferDetails? {
        val product = TimeProduct.catalog.singleOrNull { it.id == productId } ?: return null
        if (productType != BillingClient.ProductType.INAPP) return null
        return oneTimePurchaseOfferDetailsList?.singleOrNull()?.takeIf {
            it.rentalDetails == null && it.preorderDetails == null && !it.offerToken.isNullOrBlank() &&
                it.formattedPrice.isNotBlank() && product.accepts(it.priceCurrencyCode, it.priceAmountMicros)
        }
    }

    suspend fun prices(): Map<Int, String> = offers().mapNotNull { detail ->
        val offer = detail.validOffer() ?: return@mapNotNull null
        TimeProduct.catalog.single { it.id == detail.productId }.minutes to offer.formattedPrice
    }.toMap()

    suspend fun launch(activity: Activity, minutes: Int, price: String, accountId: String): Boolean {
        val product = TimeProduct.catalog.singleOrNull { it.minutes == minutes } ?: return false
        // Query fresh Play details and reject a changed quote before opening the payment sheet.
        val detail = offers().singleOrNull { it.productId == product.id } ?: return false
        val offer = detail.validOffer()?.takeIf { it.formattedPrice == price } ?: return false
        if (!ready || activity.isFinishing || activity.isDestroyed || !activity.hasWindowFocus()) return false
        val params = BillingFlowParams.newBuilder()
            .setObfuscatedAccountId(accountId)
            .setProductDetailsParamsList(listOf(BillingFlowParams.ProductDetailsParams.newBuilder()
                .setProductDetails(detail).setOfferToken(offer.offerToken ?: return false).build()))
            .build()
        return client.launchBillingFlow(activity, params).responseCode == BillingClient.BillingResponseCode.OK
    }
}
