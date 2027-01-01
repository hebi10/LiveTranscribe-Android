package com.charles.livecaptionn.comic

import com.charles.livecaptionn.settings.TranslationDuration

internal fun comicTime(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0L) / 1_000
    return (seconds / 60).toString().padStart(2, '0') + ":" + (seconds % 60).toString().padStart(2, '0')
}

/** Monotonic session clock. A recoverable page error still permits reading the next page. */
internal class ComicReadingTime(
    start: Long,
    val duration: TranslationDuration = TranslationDuration.DEFAULT,
    private val metered: Boolean = false,
) {
    private val deadline = start + duration.millis
    private var last = start
    private var total = 0L
    private var visible = false
    private var failed = false
    private var translated = false
    private var lastChange = start
    private var lastPulse: Long? = null
    private var awaitingPage = false
    var paused = false
        private set
    val reading get() = visible && !paused
    private val counting get() = reading && !failed && (!metered || translated)

    fun remaining(now: Long) = (deadline - now).coerceIn(0L, duration.millis)
    fun used(now: Long) = total + if (counting) (now.coerceAtMost(deadline) - last).coerceAtLeast(0L) else 0L

    private fun advance(now: Long) {
        total = used(now)
        last = now
    }

    fun visible(show: Boolean, now: Long) {
        advance(now)
        if (show && !visible) lastChange = now
        if (!show) translated = false
        visible = show
    }

    fun pause(stop: Boolean, now: Long) {
        advance(now)
        if (!stop && paused) lastChange = now
        if (stop) translated = false
        paused = stop
    }

    fun failed(value: Boolean, now: Long) {
        advance(now)
        if (value) translated = false
        failed = value
    }

    fun translated(now: Long, shown: Boolean = true) {
        if (!metered || !reading || failed || translated == shown) return
        advance(now)
        translated = shown
    }

    fun dialogueChanged(now: Long, hasLines: Boolean, placed: Int, notify: (blank: Boolean) -> Unit) {
        // Scrolling clears the dialogue before the overlay drops its old placement count.
        val shown = hasLines && placed > 0
        translated(now, shown)
        notify(!shown)
    }

    fun requested() {
        if (metered) awaitingPage = true
    }

    fun ownsPulse(at: Long) = lastPulse == at && counting

    fun changed(now: Long) {
        if (reading) lastChange = now
    }

    fun pauseIfIdle(now: Long): Boolean {
        if (!metered || !reading || now - lastChange < 60_000L) return false
        pause(true, now)
        return true
    }

    /** null means no request. A transition to inactive is sent exactly once. */
    fun pulse(now: Long, blank: Boolean = false): Boolean? {
        if (!metered) return null
        val previous = lastPulse
        if (!counting) {
            // A request can hold a server reservation before any Korean text is displayed.
            if (previous == null && !(awaitingPage && (blank || failed || !reading))) return null
            awaitingPage = false
            lastPulse = null
            return false
        }
        if (previous != null && now - previous < 5_000L) return null
        lastPulse = now
        return true
    }
}
