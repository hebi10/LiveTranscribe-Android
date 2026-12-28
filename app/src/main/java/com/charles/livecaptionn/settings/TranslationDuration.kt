package com.charles.livecaptionn.settings

import kotlinx.coroutines.delay

/** One deadline per translation session. Reconnecting or pausing does not grant another interval. */
enum class TranslationDuration(val minutes: Int, val label: String) {
    HALF_HOUR(30, "30분"),
    ONE_HOUR(60, "1시간"),
    NINETY_MINUTES(90, "1시간 30분"),
    TWO_HOURS(120, "2시간"),
    TWO_AND_A_HALF_HOURS(150, "2시간 30분"),
    THREE_HOURS(180, "3시간");

    val millis: Long get() = minutes * 60_000L

    internal suspend fun awaitExpiry(
        onMinutesRemaining: (Int) -> Unit = {},
        nowMs: () -> Long
    ) {
        val deadline = nowMs() + millis
        var lastMinutes = 0
        while (true) {
            val remaining = deadline - nowMs()
            if (remaining <= 0L) return
            val minutesLeft = ((remaining + 59_999L) / 60_000L).toInt()
            if (minutesLeft != lastMinutes) {
                lastMinutes = minutesLeft
                onMinutesRemaining(minutesLeft)
            }
            // Handler delay uses uptime. Recheck elapsed time after the device wakes.
            delay(minOf(remaining, 1_000L))
        }
    }

    companion object {
        val DEFAULT = HALF_HOUR
        fun fromMinutes(minutes: Int?) = entries.firstOrNull { it.minutes == minutes } ?: DEFAULT
    }
}
