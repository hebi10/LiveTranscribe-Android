package com.charles.livecaptionn.service

import kotlinx.coroutines.delay

/** Last server-confirmed balance in minutes and seconds, independent of the stop timer. */
internal fun balanceLabel(seconds: Long): String {
    val minutes = (seconds / 60).toString().padStart(2, '0')
    return "잔액 $minutes:${(seconds % 60).toString().padStart(2, '0')}"
}

/** Report the most urgent remaining-time warning once per session, including across reconnects. */
internal class BalanceWarnings {
    private var lastMinutes = Int.MAX_VALUE

    fun next(seconds: Long): Int? {
        val minutes = when (seconds) {
            in 1..60L -> 1
            in 61..300L -> 5
            else -> return null
        }
        if (minutes >= lastMinutes) return null
        lastMinutes = minutes
        return minutes
    }
}

/** True means the server confirmed exhaustion. Unknown balance must also stop input. */
internal suspend fun pollVoiceBalance(
    connectionId: () -> Long?,
    remaining: suspend (Long) -> Long?,
    notify: (Int) -> Unit,
    initial: Long? = null,
): Boolean {
    val warnings = BalanceWarnings()
    initial?.let(warnings::next)?.let(notify)
    while (true) {
        val link = connectionId()
        if (link != null) {
            val seconds = remaining(link)
            // A pause or a full reconnect can happen during one account request.
            // Discard even a stale zero and check the new connection immediately.
            if (link != connectionId()) continue
            if (seconds == null) return false
            if (seconds <= 0L) return true
            warnings.next(seconds)?.let(notify)
        }
        delay(5_000L)
    }
}
