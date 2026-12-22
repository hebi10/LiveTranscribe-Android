package com.charles.livecaptionn.comic

internal const val COMIC_SHARE_MS = 30 * 60_000L

internal fun comicTime(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0L) / 1_000
    return (seconds / 60).toString().padStart(2, '0') + ":" + (seconds % 60).toString().padStart(2, '0')
}

/** Monotonic session clock. A recoverable page error still permits reading the next page. */
internal class ComicReadingTime(start: Long) {
    private val deadline = start + COMIC_SHARE_MS
    private var last = start
    private var total = 0L
    private var visible = false
    private var failed = false
    var paused = false
        private set
    val reading get() = visible && !paused

    fun remaining(now: Long) = (deadline - now).coerceIn(0L, COMIC_SHARE_MS)
    fun used(now: Long) = total + if (reading && !failed) (now.coerceAtMost(deadline) - last).coerceAtLeast(0L) else 0L

    private fun advance(now: Long) {
        total = used(now)
        last = now
    }

    fun visible(show: Boolean, now: Long) {
        advance(now)
        visible = show
    }

    fun pause(stop: Boolean, now: Long) {
        advance(now)
        paused = stop
    }

    fun failed(value: Boolean, now: Long) {
        advance(now)
        failed = value
    }
}
