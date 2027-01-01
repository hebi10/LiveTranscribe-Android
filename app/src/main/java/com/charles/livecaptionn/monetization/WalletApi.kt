package com.charles.livecaptionn.monetization

import com.charles.livecaptionn.BuildConfig
import com.charles.livecaptionn.cloud.isRelayOrigin
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** WalletRequest has a closed set of paths and fields. Never log tokens, replies or exceptions. */
internal object WalletApi {
    suspend fun post(bearer: String, request: WalletRequest): WalletReply = withContext(Dispatchers.IO) {
        val origin = BuildConfig.CAPTION_RELAY_ORIGIN
        if (!isRelayOrigin(origin) || bearer.isEmpty() || bearer.length > 16_384 ||
            !bearer.all { it in '!'..'~' }) return@withContext WalletReply(0)

        var connection: HttpsURLConnection? = null
        try {
            val body = request.body.toByteArray(Charsets.UTF_8)
            connection = URL("$origin/v1/account/${request.op}").openConnection() as HttpsURLConnection
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.doOutput = true
            connection.connectTimeout = 5_000
            connection.readTimeout = if (request.op == "purchase" || request.op == "delete") 35_000 else 10_000
            connection.setRequestProperty("Authorization", "Bearer $bearer")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Cache-Control", "no-store")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            if (code != 200) return@withContext WalletReply(code)
            WalletReply(code, connection.inputStream.use { readBoundedVerifierResponse(it) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            WalletReply(0)
        } finally {
            connection?.disconnect()
        }
    }
}
