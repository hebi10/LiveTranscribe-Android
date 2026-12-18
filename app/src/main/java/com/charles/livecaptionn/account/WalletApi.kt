package com.charles.livecaptionn.account

import android.content.Context
import com.charles.livecaptionn.BuildConfig
import com.charles.livecaptionn.monetization.BillingIntegrityProof
import com.charles.livecaptionn.monetization.TimeProduct
import com.charles.livecaptionn.monetization.TimeReceipt
import com.charles.livecaptionn.monetization.readBoundedVerifierResponse
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class TimeEntry(val kind: String, val seconds: Long, val atMs: Long)

internal class WalletSnapshot(
    val accountId: String, val seconds: Long, val deleting: Boolean, val history: List<TimeEntry>
)

internal fun walletSnapshot(json: JSONObject): WalletSnapshot {
    val id = json.getString("accountId")
    require(id.matches(Regex("[0-9a-f]{64}")))
    val balance = json.get("balanceSeconds")
    require((balance is Long || balance is Int) && (balance as Number).toLong() >= 0)
    val deleting = json.get("deletionRequested")
    require(deleting is Boolean)
    val entries = json.optJSONArray("history")
    val history = if (entries == null) emptyList() else List(entries.length()) { i ->
        val entry = entries.getJSONObject(i)
        TimeEntry(entry.getString("kind"), entry.getLong("seconds"), entry.getLong("atMs"))
    }
    return WalletSnapshot(id, json.getLong("balanceSeconds"), deleting, history)
}

internal class WalletFailure(val code: Int) : Exception()

internal fun prepareBody(product: TimeProduct) = JSONObject().put("productId", product.id)

internal class WalletApi(context: Context) {
    private val proof = BillingIntegrityProof(context)
    suspend fun wallet(token: String) = walletSnapshot(request(token, "/v1/wallet"))
    suspend fun prepare(token: String, product: TimeProduct) =
        walletSnapshot(request(token, "/v1/prepare", prepareBody(product)))
    suspend fun deleteAccount(token: String) = walletSnapshot(request(token, "/v1/delete-account", JSONObject()))

    suspend fun credit(token: String, receipt: TimeReceipt) = walletSnapshot(request(token, "/v1/credit",
        JSONObject().put("productId", receipt.productId).put("purchaseToken", receipt.token)))

    suspend fun ticket(token: String): String = request(token, "/v1/ticket", JSONObject()).getString("ticket")
        .also { value -> require(value.matches(Regex("[A-Za-z0-9_-]{43}"))) }

    private suspend fun request(token: String, path: String, payload: JSONObject? = null): JSONObject =
        withContext(Dispatchers.IO) {
            check(!BuildConfig.DEBUG && configuredAccess() == AccountAccess.WALLET)
            val body = payload?.toString()?.toByteArray(Charsets.UTF_8)
            val integrity = if (body != null && path != "/v1/delete-account")
                proof.walletToken(path, body) ?: throw WalletFailure(403) else null
            val connection = URL(BuildConfig.LIVE_SERVICE_URL + path).openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 6000
                connection.readTimeout = 40_000
                connection.requestMethod = if (body == null) "GET" else "POST"
                connection.setRequestProperty("Cache-Control", "no-store")
                connection.setRequestProperty("Authorization", "Bearer $token")
                if (integrity != null) connection.setRequestProperty("X-LiveTranscribe-Integrity", integrity)
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                }
                val code = connection.responseCode
                if (code != 200) throw WalletFailure(code)
                val content = connection.inputStream.use { readBoundedVerifierResponse(it, 8192) }
                JSONObject(requireNotNull(content))
            } finally {
                connection.disconnect()
            }
        }
}
