package com.charles.livecaptionn.comic

import kotlin.math.abs

/** Main-thread page ownership. A quiet page is claimed once, even if the display stops emitting frames. */
internal class ComicMotion {
    private var reference: IntArray? = null
    private var changedAt = 0L
    private var revision = 0L
    private var claimed = false

    fun update(frame: IntArray, nowMs: Long, covered: BooleanArray? = null): Boolean {
        val old = reference
        if (old != null && old.size == frame.size) {
            // Compare against the last *accepted* frame. Slow drags must not look stationary.
            val threshold = maxOf(3, frame.size / 400)
            var count = 0
            for (i in frame.indices) {
                if (covered?.get(i) == true) continue
                if (abs(old[i] - frame[i]) > 24 && ++count >= threshold) break
            }
            if (count < threshold) return false
        }
        reference = frame
        revision++
        changedAt = nowMs
        claimed = false
        return true
    }

    fun claim(nowMs: Long): Long? {
        if (reference == null || claimed || nowMs - changedAt < QUIET_MS) return null
        claimed = true
        return revision
    }

    fun current(id: Long) = id == revision && claimed

    fun reset() {
        reference = null
        claimed = false
        revision++
    }

    companion object { const val QUIET_MS = 280L }
}

/** One source, translation engine and consent lifetime. No application-wide OCR history. */
internal class ComicMemory(private val capacity: Int = 160) {
    private val entries = LinkedHashMap<String, String>(capacity, 0.75f, true)
    operator fun get(text: String) = entries[text]
    fun put(text: String, translation: String) {
        if (translation.isBlank()) return
        entries[text] = translation
        if (entries.size > capacity) entries.remove(entries.keys.first())
    }
    fun clear() = entries.clear()
}
