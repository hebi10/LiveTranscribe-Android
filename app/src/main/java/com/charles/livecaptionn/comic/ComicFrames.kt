package com.charles.livecaptionn.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * All mutable state lives on the main looper. Keep only the newest pending image
 * alongside the local OCR candidate. The quiet timer also handles readers that
 * stop emitting frames the instant the page stops moving.
 */
internal class ComicFrames(
    private val scope: CoroutineScope,
    private val reader: ImageReader,
    private val readText: suspend (Bitmap) -> List<ComicBlock>,
    private val translator: ComicTranslation,
    private val overlay: ComicOverlay,
    private val onStatus: (String) -> Unit,
    private val onFailure: (String) -> Unit,
    private val controlBounds: (Int, Int) -> List<Rect> = { _, _ -> emptyList() },
    private val onAuthBlocked: (String) -> Unit = onFailure,
    private val onBusyChanged: (Boolean) -> Unit = {},
    private val onRetryBlocked: (Boolean) -> Unit = {},
    private val readDetailed: suspend (Bitmap) -> List<ComicBlock> = readText,
    private val onPageFailed: () -> Unit = {},
    private val onDialogue: (List<ComicBlock>) -> Unit = {},
    private val onNotice: (String) -> Unit = {},
    private val readRegion: suspend (Bitmap) -> List<ComicBlock> = readDetailed,
    private val book: ComicBookOptions = ComicBookOptions(),
    private val onPageChanged: () -> Unit = {},
    private val onNoTranslation: () -> Unit = {},
    private val readSupplement: suspend (Bitmap) -> List<ComicBlock> = readRegion,
    private val redrawPage: () -> Unit = {},
) : Closeable {
    private val handler = Handler(Looper.getMainLooper())
    private val motion = ComicMotion()
    private val grid = ComicSampleGrid(reader.width, reader.height)
    private var pending: Image? = null
    private var exclusions = emptyList<Rect>()
    private var displayed = emptyList<ComicBlock>()
    private var displayedPaper = emptyMap<ComicBox, ComicPaper>()
    private var missingOnly = false
    private var awaitingRetry = false
    private var pendingRegion: ComicBox? = null
    private var waitingForSurface = false
    private var busy = false
    private var retryBlocked = false
    private var waitingForServer = false
    private var translating: Job? = null
    private var recognizingPage: Long? = null
    var supplementalReads = 0
        private set
    var supplementalBalloons = 0
        private set
    private var active = false
    private var closed = false
    private var nextSample = 0L
    private var queued = false
    private val read = Runnable {
        queued = false
        guard { sample() }
    }
    private var lastHint: String? = null
    fun isReadingHint(message: String): Boolean = lastHint == message
    private val dismissHint = Runnable { if (!closed) overlay.hide() }
    private val missingRetryFrame = Runnable {
        if (awaitingRetry && active && !closed) {
            awaitingRetry = false
            pendingRegion = null
            waitingForSurface = false
            // We cannot verify that the previous page is still visible.
            displayed = emptyList()
            displayedPaper = emptyMap()
            onDialogue(emptyList())
            onNotice("화면을 다시 읽지 못했어요.")
            onPageFailed()
            onStatus("현재 화면을 읽지 못했어요. 다시 번역을 눌러 주세요.")
            setBusy(false)
        }
    }
    private val endWait = Runnable {
        waitingForServer = false
        setBlocked(false)
        if (active && !closed) onStatus("다시 번역을 눌러 주세요.")
    }

    init {
        reader.setOnImageAvailableListener({
            if (!closed && !queued) {
                queued = true
                handler.postAtTime(read, maxOf(SystemClock.uptimeMillis(), nextSample))
            }
        }, handler)
    }

    fun setVisible(visible: Boolean) {
        if (closed || active == visible) return
        active = visible
        motion.reset()
        invalidate()
        setBusy(false)
        guard {
            // Never reuse a frame that predates a foreground / visibility change.
            reader.acquireLatestImage()?.close()
        }
    }

    private fun setBusy(value: Boolean) {
        if (busy == value) return
        busy = value
        if (!closed) onBusyChanged(value)
    }

    private fun setBlocked(value: Boolean) {
        if (retryBlocked == value) return
        retryBlocked = value
        if (!value) handler.removeCallbacks(endWait)
        if (!closed) onRetryBlocked(value)
    }

    fun showOriginal(original: Boolean) {
        if (!active || closed || busy) return
        guard {
            if (original) {
                stopSupplement()
                overlay.hide()
            } else if (displayed.isNotEmpty()) overlay.show(displayed, reader.width, reader.height, displayedPaper)
        }
    }

    // Manual controls take precedence while a still page waits for its one late frame.
    private fun stopSupplement() {
        if (busy || recognizingPage == null) return
        recognizingPage = null
        translating?.cancel()
        discardPending()
    }

    /** The service reattaches the existing output surface after this returns true. */
    fun retryCurrentPage(waitForSurface: Boolean = false, region: ComicBox? = null): Boolean {
        if (closed || !active || busy || retryBlocked) return false
        guard {
            // Consume any queued page turn before backing up the visible translations.
            sample()
        }
        if (closed || !active || busy || retryBlocked) return false
        stopSupplement()
        handler.removeCallbacks(dismissHint)
        discardPending()
        lastHint = null
        overlay.hide()
        awaitingRetry = true
        pendingRegion = region
        waitingForSurface = waitForSurface
        setBusy(true)
        onStatus("현재 화면의 대사를 다시 읽고 있습니다.")
        handler.postDelayed(missingRetryFrame, 2_500L)
        return true
    }

    /** Drop frames from before the controls and lettering disappeared. */
    fun resumeRetryCapture(): Boolean {
        if (!active || closed || !awaitingRetry || !waitingForSurface) return false
        reader.acquireLatestImage()?.close()
        waitingForSurface = false
        return true
    }

    private inline fun guard(action: () -> Unit) {
        if (closed) return
        try {
            action()
        } catch (_: RuntimeException) {
            onFailure("화면을 읽지 못했습니다. 만화 앱을 다시 선택해 주세요.")
        }
    }

    private fun sampleMask(bounds: List<Rect>): BooleanArray? {
        if (bounds.isEmpty()) return null
        val mask = BooleanArray(COLS * ROWS)
        for (box in bounds) grid.mark(mask, box.left, box.top, box.right, box.bottom)
        return mask
    }

    private fun sample() {
        val image = reader.acquireLatestImage() ?: return
        try {
            if (!active || waitingForSurface) return
            val now = SystemClock.uptimeMillis()
            nextSample = now + ComicMotion.SAMPLE_MS
            val plane = image.planes[0]
            val bytes = plane.buffer
            val mask = overlay.covered
            val controls = controlBounds(image.width, image.height)
            val controlMask = sampleMask(controls)
            val ignore = sampleMask(mask)
            val luma = IntArray(COLS * ROWS)
            // Status and navigation animations outside the reading area cannot change dialogue.
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            for (r in grid.sampledRows) {
                val rowOffset = grid.y(r) * rowStride
                for (c in 0 until COLS) {
                    val i = r * COLS + c
                    val offset = rowOffset + grid.x(c) * pixelStride
                    luma[i] = ((bytes.get(offset).toInt() and 255) +
                        2 * (bytes.get(offset + 1).toInt() and 255) +
                        (bytes.get(offset + 2).toInt() and 255)) / 4
                }
            }
            val changed = motion.update(luma, now, ignore, controlMask)
            if (changed) onPageChanged()
            if (changed || awaitingRetry) {
                val refresh = awaitingRetry && !changed
                if (refresh) {
                    awaitingRetry = false
                    handler.removeCallbacks(missingRetryFrame)
                    motion.refresh(luma, now)
                } else {
                    invalidate()
                    if (!waitingForServer) setBlocked(false)
                }
                pending = image
                exclusions = mask + controls
                if (changed && mask.isNotEmpty()) {
                    // A scrolling reader supplies a clean frame on its own.
                    handler.postDelayed({
                        if (active && !closed && pending === image && !awaitingRetry) redrawPage()
                    }, ComicMotion.SAMPLE_MS)
                }
                recognize(image.width, image.height, refresh)
            } else if (motion.pendingId != null || recognizingPage?.let(motion::current) == true) {
                pending?.close()
                pending = image
                exclusions = mask + controls
            }
        } finally {
            if (pending !== image) image.close()
        }
    }

    private suspend fun capture(): Bitmap? {
        // Flush queued motion before both OCR and the final quiet check. A new page
        // cancels this job synchronously and must retain its own pending image.
        sample()
        currentCoroutineContext().ensureActive()
        val image = pending ?: return null
        pending = null
        return image.use {
            val bitmap = it.toComicBitmap()
            if (exclusions.isNotEmpty()) {
                val canvas = Canvas(bitmap)
                val paint = Paint().apply { color = Color.WHITE }
                for (area in exclusions) canvas.drawRect(area, paint)
            }
            bitmap
        }
    }

    private fun Bitmap.ink(mask: List<Rect>) = ComicLateInk(width, height,
        mask.map { ComicBox(it.left, it.top, it.right, it.bottom) }) { y, row ->
        getPixels(row, 0, width, 0, y, width, 1)
    }

    private suspend fun additions(
        bitmap: Bitmap, initial: ComicLateInk, originals: List<ComicBlock>,
    ): List<ComicBlock> {
        val mask = exclusions + overlay.covered + controlBounds(bitmap.width, bitmap.height)
        val areas = withContext(Dispatchers.Default) { initial.changes(bitmap.ink(mask)) }
        var found = emptyList<ComicBlock>()
        for (area in areas) {
            currentCoroutineContext().ensureActive()
            val crop = area.padded(64, bitmap.width, bitmap.height)
            supplementalReads++
            val lines = bitmap.readComicRegion(crop, readSupplement).filter { line ->
                // Padding is context only. Never translate neighbouring text, controls or lettering.
                line.left < area.right && line.right > area.left && line.top < area.bottom &&
                    line.bottom > area.top && originals.none { it.overlapsReading(line) } &&
                    mask.none { it.intersects(line.left, line.top, line.right, line.bottom) }
            }
            found = mergeComicReadings(found, lines)
        }
        supplementalBalloons = found.size
        return found.comicReadingOrder(book.rightToLeft)
    }

    private fun recognize(width: Int, height: Int, refresh: Boolean) {
        val page = motion.pendingId ?: return
        val region = pendingRegion.takeIf { refresh }
        pendingRegion = null
        recognizingPage = page
        supplementalReads = 0
        supplementalBalloons = 0
        onNotice("")
        setBusy(true)
        translating = scope.launch {
            var reading = true
            var paper = emptyMap<ComicBox, ComicPaper>()
            suspend fun prepare(bitmap: Bitmap, blocks: List<ComicBlock>): List<ComicBlock> {
                paper = withContext(Dispatchers.Default) { overlay.paper(bitmap, blocks) }
                return blocks
            }
            var progress: Job? = null
            var showingProgress = false
            fun recover(message: String, failed: Boolean = true, emptyPage: Boolean = false) {
                if (active && motion.current(page)) guard { sample() }
                if (!active || closed || (!motion.current(page) && motion.pendingId != page)) return
                if (failed) {
                    if (!refresh && displayed.isNotEmpty()) missingOnly = true
                    onPageFailed()
                }
                val useNotice = !emptyPage || displayed.isNotEmpty()
                if (useNotice) onNotice(message)
                if (showingProgress) overlay.hide()
                if (refresh && displayed.isNotEmpty() && overlay.covered.isEmpty()) {
                    guard { overlay.show(displayed, width, height, displayedPaper) }
                }
                // Only an empty page needs the zoom hint. Errors stay in the controls.
                if (useNotice) onStatus(message) else hint(message, width, height)
            }
            fun publish(translated: List<ComicBlock>, supplement: Boolean = false) {
                // A reply can race the next scheduled 65 ms sample.
                sample()
                if (!active || !motion.current(page)) return
                try {
                    lastHint = null
                    showingProgress = false
                    val lettered = book.letter(translated)
                    val next = when {
                        supplement -> mergeComicReadings(displayed, lettered).comicReadingOrder(book.rightToLeft)
                        refresh -> mergeComicReadings(lettered, displayed).comicReadingOrder(book.rightToLeft)
                        else -> lettered
                    }
                    val visible = next.mapTo(mutableSetOf()) { it.bounds }
                    val nextPaper = (displayedPaper + paper).filterKeys { it in visible }
                    overlay.show(next, width, height, nextPaper)
                    displayedPaper = nextPaper
                    displayed = next
                    onDialogue(displayed)
                } catch (_: RuntimeException) {
                    onFailure("다른 앱 위에 표시 권한을 확인해 주세요.")
                }
            }
            try {
                var baseline: ComicLateInk? = null
                var capturedMask = emptyList<Rect>()
                val blocks = motion.readPage(
                    nowMs = SystemClock::uptimeMillis,
                    capture = { capture()?.also { capturedMask = exclusions } },
                    recognize = { bitmap ->
                        val mask = capturedMask
                        val found = if (region != null) bitmap.readComicRegion(region, readRegion)
                        else {
                            val lines = if (refresh) readDetailed(bitmap) else readText(bitmap)
                            val (backgrounds, ink) = withContext(Dispatchers.Default) {
                                bitmap.withComicBackgrounds(lines) to
                                    if (!refresh && lines.isNotEmpty()) bitmap.ink(mask) else null
                            }
                            baseline = ink
                            backgrounds
                        }
                        prepare(bitmap, found.comicReadingOrder(book.rightToLeft))
                    },
                    samePixels = { first, latest ->
                        withContext(Dispatchers.Default) { first.sameAs(latest) }
                    },
                    release = Bitmap::recycle,
                ) ?: return@launch
                sample()
                ensureActive()
                if (!motion.current(page)) return@launch
                // Keep at most one newer frame, even if it arrived during the first OCR or request.
                if (baseline == null) {
                    recognizingPage = null
                    discardPending()
                }
                if (blocks.isEmpty()) {
                    if (displayed.isEmpty()) {
                        motion.noDialogue(page)
                        onNoTranslation()
                    }
                    recover("대사를 찾지 못했어요. 원문 언어를 확인하거나 글씨를 확대해 보세요.",
                        failed = false, emptyPage = true)
                    return@launch
                }
                reading = false
                if (retryBlocked) {
                    recover("번역 요청이 많아요. 잠시 후 다시 시도해 주세요.")
                    return@launch
                }
                if (refresh && displayed.isNotEmpty()) {
                    // The original is now captured and the page hasn't moved. Keep the
                    // previous translation readable while the new batches are in flight.
                    guard { overlay.show(displayed, width, height, displayedPaper) }
                    ensureActive()
                }
                onStatus("말풍선을 번역하고 있습니다.")
                // The foreground notification may be hidden. Only show progress for a slow page
                // with no cached lettering, and keep it in the same touch-through window.
                progress = launch {
                    delay(800L)
                    if (active && motion.current(page) && overlay.covered.isEmpty()) {
                        guard {
                            overlay.showHint("말풍선 번역 중…", width, height)
                            showingProgress = true
                        }
                    }
                }
                val result = translator.run(blocks, refresh, missingOnly || region != null) { publish(it) }
                ensureActive()
                if (active && motion.current(page)) {
                    if (displayed.isEmpty()) onNoTranslation()
                    missingOnly = result.untranslated > 0 || (region != null && missingOnly)
                    if (result.untranslated > 0) {
                        val message = when {
                            result.nonKorean > 0 -> "한국어 번역을 받지 못한 대사 ${result.nonKorean}개는 원문을 유지했어요."
                            result.displayed == 0 -> "원문이 그대로 남았어요. 원문 언어를 확인해 주세요."
                            else -> "대사 ${result.untranslated}개는 원문을 유지했어요. 다시 번역할 수 있어요."
                        }
                        recover(message, failed = false)
                    } else if (result.displayed == 0 && result.retained > 0) {
                        if (showingProgress) overlay.hide()
                        onStatus("이름이나 약어는 원문을 유지했습니다.")
                    } else onStatus("스크롤을 멈추면 다음 대사를 번역합니다.")
                }
                val initial = baseline ?: return@launch
                // A successfully retained abbreviation can precede the first translatable line.
                val retainedOnly = result.retained > 0 && result.untranslated == 0
                if (!active || !motion.current(page) || retryBlocked ||
                    (displayed.isEmpty() && !retainedOnly)) return@launch
                progress.cancel()
                setBusy(false)
                reading = true
                val late = motion.readSupplement(page, capture = ::capture,
                    recognize = { prepare(it, additions(it, initial, blocks)) }, release = Bitmap::recycle)
                    ?: return@launch
                if (late.isEmpty()) return@launch
                sample()
                ensureActive()
                if (!active || !motion.current(page) || retryBlocked) return@launch
                recognizingPage = null
                discardPending()
                reading = false
                setBusy(true)
                val extra = translator.run(late, refresh = true, missingOnly = true) { publish(it, supplement = true) }
                ensureActive()
                if (active && motion.current(page) && extra.untranslated > 0) {
                    missingOnly = true
                    recover("추가 대사 ${extra.untranslated}개는 원문을 유지했어요. 다시 번역할 수 있어요.", failed = false)
                }
            } catch (_: ComicQuotaExceeded) {
                if (active && motion.current(page)) onFailure("번역 시간을 모두 사용해 화면 공유를 종료했습니다.")
            } catch (_: ComicUsageConflict) {
                if (active && motion.current(page)) onFailure("다른 작업이 진행 중입니다. 잠시 후 다시 시도해 주세요.")
            } catch (_: ComicAuthBlocked) {
                if (active && motion.current(page)) {
                    setVisible(false)
                    onAuthBlocked("번역 서버에서 요청을 거부했습니다. 공유를 종료한 뒤 다시 시도해 주세요.")
                }
            } catch (limited: ComicRateLimited) {
                if (active && motion.current(page)) {
                    waitingForServer = limited.retryAfterMs > 0
                    setBlocked(!limited.retryAllowed || waitingForServer)
                    if (retryBlocked) {
                        // Without explicit instructions allow a new page immediately, or
                        // let the reader retry the same page after one relay quota window.
                        val wait = if (waitingForServer) limited.retryAfterMs else 60_000L
                        handler.postDelayed(endWait, wait.coerceAtMost(COMIC_MAX_RETRY_MS))
                    }
                    recover(if (retryBlocked) "번역 요청이 많아요. 잠시 후 다시 시도해 주세요."
                        else "이전 번역이 끝나면 다시 번역을 눌러 주세요.")
                }
            } catch (_: CancellationException) {
                // Distinguish a cancelled page from an independently cancelled provider task.
                ensureActive()
                recover("번역이 끊겼어요. 다시 번역을 눌러 주세요.")
            } catch (_: Exception) {
                recover(when {
                    reading -> "글자를 읽지 못했어요. 화면을 맞추고 다시 번역해 주세요."
                    displayed.isNotEmpty() -> "일부 번역을 받지 못했어요. 다시 번역을 눌러 주세요."
                    else -> "번역이 끊겼어요. 다시 번역을 눌러 주세요."
                })
            } catch (_: LinkageError) {
                if (motion.current(page) || motion.pendingId == page) {
                    onFailure("만화 글자를 읽을 수 없습니다. 잠시 뒤 다시 시도해 주세요.")
                }
            } finally {
                if (recognizingPage == page) {
                    recognizingPage = null
                    discardPending()
                }
                progress?.cancel()
                if (!awaitingRetry && (motion.current(page) || motion.pendingId == page)) setBusy(false)
            }
        }
    }

    // Show a short, touch-through hint even if the user has disabled Android notifications.
    // Do not obscure any successful translations or repeat it on every blank panel.
    private fun hint(message: String, width: Int, height: Int) {
        if (!active || closed) return
        if (lastHint != message && overlay.covered.isEmpty()) {
            lastHint = message
            guard {
                overlay.showHint(message, width, height)
                handler.postDelayed(dismissHint, 2_600L)
            }
        }
        onStatus(message)
    }

    private fun discardPending() {
        pending?.close()
        pending = null
        exclusions = emptyList()
    }

    private fun invalidate() {
        pendingRegion = null
        handler.removeCallbacks(dismissHint)
        handler.removeCallbacks(missingRetryFrame)
        awaitingRetry = false
        waitingForSurface = false
        displayed = emptyList()
        displayedPaper = emptyMap()
        missingOnly = false
        onNotice("")
        onDialogue(emptyList())
        recognizingPage = null
        discardPending()
        translating?.cancel()
        translating = null
        overlay.hide()
    }

    override fun close() {
        if (closed) return
        closed = true
        active = false
        reader.setOnImageAvailableListener(null, null)
        handler.removeCallbacksAndMessages(null)
        invalidate()
        motion.reset()
        translator.clear()
    }

    companion object {
        private const val COLS = ComicMotion.COLS
        private const val ROWS = ComicMotion.ROWS
    }
}

/** Keep the parent frame alive until motion detection has compared it to the last sample. */
internal suspend fun Bitmap.readComicRegion(
    box: ComicBox, recognize: suspend (Bitmap) -> List<ComicBlock>,
): List<ComicBlock> = withContext(Dispatchers.Default) {
    val crop = Bitmap.createBitmap(this@readComicRegion, box.left, box.top, box.width, box.height)
    try {
        crop.withComicBackgrounds(recognize(crop)).map {
            it.copy(left = it.left + box.left, top = it.top + box.top,
                right = it.right + box.left, bottom = it.bottom + box.top)
        }
    } finally {
        if (crop !== this@readComicRegion) crop.recycle()
    }
}

/** RGBA_8888 row strides often include alignment padding; never treat it as page content. */
internal fun Image.toComicBitmap(): Bitmap {
    val plane = planes[0]
    check(plane.pixelStride == 4 && plane.rowStride % 4 == 0)
    val paddedWidth = plane.rowStride / 4
    val bytes = plane.buffer
    val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    if (paddedWidth == width) {
        result.copyPixelsFromBuffer(bytes)
    } else {
        // The last row need not include padding. Only read the visible pixels.
        val buffer = java.nio.ByteBuffer.allocate(width * height * 4)
        for (y in 0 until height) {
            val start = y * plane.rowStride
            bytes.limit(start + width * 4)
            bytes.position(start)
            buffer.put(bytes)
        }
        buffer.flip()
        result.copyPixelsFromBuffer(buffer)
    }
    return result
}
