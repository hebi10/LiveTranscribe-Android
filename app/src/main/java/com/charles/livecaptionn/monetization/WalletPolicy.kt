package com.charles.livecaptionn.monetization

import org.json.JSONException
import org.json.JSONObject

internal enum class TimePack(val productId: String, val label: String, val minutes: Int) {
    HALF_HOUR("time_30m", "30분", 30),
    ONE_HOUR("time_60m", "1시간", 60),
    THREE_HOURS("time_180m", "3시간", 180);

    fun matches(currency: String, micros: Long): Boolean =
        currency == "KRW" && micros == minutes * 100L * 1_000_000L

    companion object {
        fun find(id: String): TimePack? = entries.firstOrNull { it.productId == id }
    }
}

internal data class WalletState(
    val signedIn: Boolean = false,
    val seconds: Long? = null,
    val images: Int? = null,
    val busy: Boolean = false,
    val message: String? = null,
    val accountId: String? = null,
    val loginReady: Boolean = false,
    val salesEnabled: Boolean = false,
    val prices: Map<TimePack, String> = emptyMap(),
    val checkoutPending: Boolean = false,
    val billingMessage: String? = null,
    val audioActive: Boolean = false,
    val demo: Boolean = false
) {
    val remainingTime: String get() {
        val total = seconds ?: return "확인 필요"
        return buildList {
            if (total >= 3600) add("${total / 3600}시간")
            if (total / 60 % 60 > 0) add("${total / 60 % 60}분")
            if (total % 60 > 0 || total == 0L) add("${total % 60}초")
        }.joinToString(" ")
    }
    val remainingImages: String get() = images?.let { "$it / 5장" } ?: "확인 필요"

    fun afterPurchase(pack: TimePack): String? {
        val current = seconds ?: return null
        val extra = pack.minutes * 60L
        if (current > Long.MAX_VALUE - extra) return null
        return copy(seconds = current + extra).remainingTime
    }

    fun canBuy(pack: TimePack, salesBuild: Boolean, sessionBusy: Boolean): Boolean =
        !demo && salesBuild && salesEnabled && signedIn && accountId != null && afterPurchase(pack) != null &&
            !busy && !sessionBusy && !checkoutPending && !prices[pack].isNullOrBlank()

    fun failed(status: Int): WalletState = copy(
        seconds = when (status) {
            402 -> 0L
            429 -> seconds
            else -> null
        },
        images = when (status) {
            429 -> 0
            402 -> images
            else -> null
        },
        billingMessage = null,
        salesEnabled = false,
        prices = emptyMap(),
        message = when (status) {
            401, 403 -> "로그인 정보를 확인할 수 없습니다. 같은 Google 계정으로 다시 로그인해 주세요."
            402 -> "남은 번역 시간이 없습니다."
            409 -> "다른 작업이 진행 중입니다. 잠시 후 다시 확인해 주세요."
            429 -> "오늘의 이미지 번역 한도를 모두 사용했습니다."
            else -> "잔액을 확인하지 못했습니다. 연결 상태를 확인하고 다시 시도해 주세요."
        }
    )
}

internal enum class ReceiptState { PURCHASED, PENDING, UNKNOWN }

internal class TimeReceipt(
    val productId: String,
    val token: String,
    val owner: String?,
    val quantity: Int,
    val state: ReceiptState
)

internal class ReceiptBatch(
    val orders: List<WalletRequest>,
    val pending: Boolean,
    val unresolved: Boolean
)

private val accountPattern = Regex("[a-f0-9]{64}")
private val receiptPattern = Regex("[A-Za-z0-9._:/-]{10,1500}")
private val usagePattern = Regex("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}")

// The server alone grants and consumes. A failed verification must remain retryable on resume.
internal fun timeReceipts(owner: String?, receipts: List<TimeReceipt>): ReceiptBatch {
    val orders = mutableMapOf<String, WalletRequest>()
    var pending = false
    var unresolved = false
    for (receipt in receipts) {
        val pack = TimePack.find(receipt.productId) ?: continue
        when {
            owner == null || receipt.owner != owner || !accountPattern.matches(owner) -> unresolved = true
            receipt.state == ReceiptState.PENDING -> pending = true
            receipt.state != ReceiptState.PURCHASED || receipt.quantity != 1 ||
                !receiptPattern.matches(receipt.token) -> unresolved = true
            else -> orders[receipt.token] = WalletRequest.purchase(pack, receipt.token)
        }
    }
    return ReceiptBatch(orders.values.toList(), pending, unresolved)
}

internal class WalletRequest private constructor(val op: String, val body: String) {
    companion object {
        val balance = WalletRequest("balance", "{}")
        val delete = WalletRequest("delete", "{}")

        fun purchase(pack: TimePack, token: String): WalletRequest {
            require(receiptPattern.matches(token))
            return WalletRequest("purchase", JSONObject().put("productId", pack.productId)
                .put("purchaseToken", token).toString())
        }

        fun usage(op: String, id: String, active: Boolean): WalletRequest? {
            if (!usagePattern.matches(id)) return null
            val body = JSONObject().put("id", id)
            when (op) {
                "comic/pulse" -> body.put("active", active)
                "comic/end" -> Unit
                "image/finish" -> body.put("saved", active)
                else -> return null
            }
            return WalletRequest(op, body.toString())
        }
    }
}

internal class WalletBalance(
    val accountId: String, val seconds: Long, val images: Int, val salesEnabled: Boolean,
    val audioActive: Boolean
)

internal fun parseWalletBalance(raw: String, owner: String?): WalletBalance? {
    val data = try { JSONObject(raw) } catch (_: JSONException) { return null }
    val account = data.opt("accountId") as? String ?: return null
    if (!accountPattern.matches(account) || (owner != null && account != owner)) return null
    val seconds = when (val value = data.opt("seconds")) {
        is Int -> value.toLong()
        is Long -> value
        else -> return null
    }
    val images = data.opt("images") as? Int ?: return null
    val sales = data.opt("salesEnabled") as? Boolean ?: return null
    // Older relays and accounts without an audio reservation omit this flag.
    val audioActive = if (data.has("audioActive")) data.opt("audioActive") as? Boolean ?: return null else false
    if (seconds < 0 || images !in 0..5) return null
    return WalletBalance(account, seconds, images, sales, audioActive)
}
