package com.charles.livecaptionn.comic

import kotlin.math.abs
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Project each mask once, instead of checking every overlay rectangle at every sample. */
internal class ComicSampleGrid(width: Int, height: Int) {
    private val columns = IntArray(ComicMotion.COLS) { (2 * it + 1) * width / (2 * ComicMotion.COLS) }
    private val rows = IntArray(ComicMotion.ROWS) { (2 * it + 1) * height / (2 * ComicMotion.ROWS) }
    private val edge = minOf(width, height) / 16
    private val start = rows.lowerBound(edge)
    private val end = rows.lowerBound(height - edge)
    val sampledRows = start until end
    fun x(column: Int) = columns[column]
    fun y(row: Int) = rows[row]

    fun mark(mask: BooleanArray, left: Int, top: Int, right: Int, bottom: Int) {
        val from = columns.lowerBound(left)
        val to = columns.lowerBound(right)
        if (from >= to) return
        val first = maxOf(start, rows.lowerBound(top))
        val last = minOf(end, rows.lowerBound(bottom))
        for (row in first until last) {
            val offset = row * columns.size
            mask.fill(true, offset + from, offset + to)
        }
    }

    private fun IntArray.lowerBound(pixel: Int): Int {
        var lo = 0
        var hi = size
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (this[mid] < pixel) lo = mid + 1 else hi = mid
        }
        return lo
    }
}

/** Main-thread page ownership. A quiet page is claimed once, even if the display stops emitting frames. */
internal class ComicMotion {
    private var reference: IntArray? = null
    private var previousControls: BooleanArray? = null
    private var changedAt = 0L
    private var revision = 0L
    private var claimed = false
    private var waitingForDialogue = false
    private val reading = Mutex()
    private var supplemented = false
    private var interruptedPreview = false

    val pendingId: Long? get() = revision.takeIf { reference != null && !claimed }

    fun noDialogue(id: Long) {
        if (current(id)) waitingForDialogue = true
    }

    fun update(
        frame: IntArray,
        nowMs: Long,
        covered: BooleanArray? = null,
        controls: BooleanArray? = null,
    ): Boolean {
        val old = reference
        val previous = previousControls
        previousControls = controls
        if (old != null && old.size == frame.size) {
            // Compare against the last *accepted* frame. Slow drags must not look stationary.
            // A blank loading page can gain just one short line. Give that change a
            // fresh quiet window without cancelling a page that already has text.
            val threshold = if (waitingForDialogue) 1 else maxOf(3, frame.size / 400)
            var count = 0
            var left = COLS
            var right = -1
            var top = ROWS
            var bottom = -1
            // A blinking control confined to one tiny area must not keep cancelling a still page.
            // Changes spread across the page still invalidate sparse ink immediately.
            var localized = !waitingForDialogue && frame.size == COLS * ROWS
            for (i in frame.indices) {
                if (controls?.get(i) == true) continue
                // A moved or collapsed clock exposes page pixels for the first time.
                // Remember the background, not the time that happened to be on screen.
                if (previous?.get(i) == true) old[i] = frame[i]
                if (covered?.get(i) == true || abs(old[i] - frame[i]) <= 24) continue
                count++
                if (localized) {
                    val x = i % COLS
                    val y = i / COLS
                    left = minOf(left, x)
                    right = maxOf(right, x)
                    top = minOf(top, y)
                    bottom = maxOf(bottom, y)
                    localized = right - left < 6 && bottom - top < 6
                }
                if (!localized && count >= threshold) break
            }
            if (localized || count < threshold) return false
        }
        // After one false start, avoid running OCR at every brief pause in a slow drag.
        if (!claimed && reading.isLocked) interruptedPreview = true
        accept(frame, nowMs)
        return true
    }

    fun refresh(frame: IntArray, nowMs: Long) {
        // Use only the final clean frame for expensive, multi-pass recognition.
        interruptedPreview = true
        accept(frame, nowMs)
    }

    private fun accept(frame: IntArray, nowMs: Long) {
        reference = frame.copyOf()
        revision++
        supplemented = false
        changedAt = nowMs
        claimed = false
        waitingForDialogue = false
    }

    fun claim(nowMs: Long): Long? {
        if (reference == null || claimed || nowMs - changedAt < QUIET_MS) return null
        claimed = true
        interruptedPreview = false
        return revision
    }

    fun current(id: Long) = id == revision && claimed

    /**
     * Read locally after two sample intervals, but withhold text until the full quiet window.
     * A cancelled native recognizer can still own its input. Serialize reads and wait for
     * the child to finish before recycling the image, including when the user scrolls.
     */
    suspend fun <Frame : Any> readPage(
        nowMs: () -> Long,
        capture: suspend () -> Frame?,
        recognize: suspend (Frame) -> List<ComicBlock>,
        samePixels: suspend (Frame, Frame) -> Boolean,
        release: (Frame) -> Unit,
    ): List<ComicBlock>? {
        val page = pendingId ?: return null
        suspend fun recoverEmpty(initial: List<ComicBlock>, checked: Frame): List<ComicBlock>? {
            var blocks = initial
            var lastRead = checked
            try {
                for (attempt in 0 until EMPTY_PAGE_RETRIES) {
                    if (blocks.isNotEmpty() || !current(page)) break
                    // Readers can emit one last small correction while local OCR is busy.
                    // Give late text a chance without continuously reading a localized animation.
                    if (attempt > 0) delay(QUIET_MS)
                    val newest = capture() ?: break
                    try {
                        if (samePixels(lastRead, newest) || !current(page)) break
                        blocks = recognize(newest)
                    } finally {
                        if (lastRead !== checked) release(lastRead)
                        lastRead = newest
                    }
                }
                return blocks.takeIf { current(page) }
            } finally {
                if (lastRead !== checked) release(lastRead)
            }
        }

        val quietAt = changedAt + QUIET_MS
        val startAt = if (interruptedPreview) quietAt else changedAt + 2 * SAMPLE_MS
        delay((startAt - nowMs()).coerceAtLeast(1L))
        return reading.withLock {
            if (pendingId != page) return null
            val image = capture() ?: return null
            try {
                if (pendingId != page) return null
                // A prior native read may have kept us waiting beyond the quiet window.
                if (claim(nowMs()) == page) return recoverEmpty(recognize(image), image)
                supervisorScope {
                    val preview = async { recognize(image) }
                    delay(quietAt - nowMs())
                    if (pendingId != page) return@supervisorScope null
                    val latest = capture()
                    try {
                        if (pendingId != page || claim(nowMs()) != page) return@supervisorScope null
                        // A small glyph or punctuation change can be invisible to the motion grid.
                        val (checked, blocks) = if (latest == null || samePixels(image, latest)) {
                            image to preview.await()
                        } else {
                            preview.cancelAndJoin()
                            latest to recognize(latest)
                        }
                        recoverEmpty(blocks, checked)
                    } finally {
                        if (latest != null) release(latest)
                    }
                }
            } finally {
                release(image)
            }
        }
    }

    /** Wait once after the first result. A reader can emit just one late frame,
     * or none at all. Never request a new page or wait for another callback. */
    suspend fun <Frame : Any> readSupplement(
        page: Long,
        capture: suspend () -> Frame?,
        recognize: suspend (Frame) -> List<ComicBlock>,
        release: (Frame) -> Unit,
    ): List<ComicBlock>? {
        if (!current(page) || supplemented || waitingForDialogue) return null
        supplemented = true
        delay(1_150L)
        return reading.withLock {
            if (!current(page)) return null
            val latest = capture() ?: return null
            try {
                if (!current(page)) return null
                recognize(latest).takeIf { current(page) }
            } finally {
                release(latest)
            }
        }
    }

    fun reset() {
        reference = null
        previousControls = null
        claimed = false
        waitingForDialogue = false
        interruptedPreview = false
        revision++
    }

    companion object {
        const val COLS = 64
        const val ROWS = 96
        const val SAMPLE_MS = 65L
        const val QUIET_MS = 280L
        private const val EMPTY_PAGE_RETRIES = 2
    }
}

/** One translation engine and consent lifetime. Keys include the page language. */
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
