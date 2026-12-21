package com.charles.livecaptionn.comic

import android.graphics.Bitmap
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
) : Closeable {
    private val handler = Handler(Looper.getMainLooper())
    private val motion = ComicMotion()
    private var pending: Image? = null
    private var translating: Job? = null
    private var recognizingPage: Long? = null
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
        invalidate()
        motion.reset()
        guard {
            // Never reuse a frame that predates a foreground / visibility change.
            reader.acquireLatestImage()?.close()
        }
    }

    private inline fun guard(action: () -> Unit) {
        if (closed) return
        try {
            action()
        } catch (_: RuntimeException) {
            onFailure("화면을 읽지 못했습니다. 만화 앱을 다시 선택해 주세요.")
        }
    }

    private fun sample() {
        val image = reader.acquireLatestImage() ?: return
        try {
            if (!active) return
            val now = SystemClock.uptimeMillis()
            nextSample = now + ComicMotion.SAMPLE_MS
            val plane = image.planes[0]
            val bytes = plane.buffer
            val mask = overlay.covered
            val ignore = if (mask.isEmpty()) null else BooleanArray(COLS * ROWS)
            val luma = IntArray(COLS * ROWS)
            // Status and navigation animations outside the reading area cannot change dialogue.
            val edge = minOf(image.width, image.height) / 16
            for (r in 0 until ROWS) {
                val y = (2 * r + 1) * image.height / (2 * ROWS)
                if (y < edge || y >= image.height - edge) continue
                for (c in 0 until COLS) {
                    val x = (2 * c + 1) * image.width / (2 * COLS)
                    val i = r * COLS + c
                    val offset = y * plane.rowStride + x * plane.pixelStride
                    luma[i] = ((bytes.get(offset).toInt() and 255) +
                        2 * (bytes.get(offset + 1).toInt() and 255) +
                        (bytes.get(offset + 2).toInt() and 255)) / 4
                    if (ignore != null) ignore[i] = mask.any { it.contains(x, y) }
                }
            }
            if (motion.update(luma, now, ignore)) {
                invalidate()
                pending = image
                recognize(image.width, image.height)
            } else if (motion.pendingId != null || recognizingPage?.let(motion::current) == true) {
                pending?.close()
                pending = image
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
        return image.use { it.toComicBitmap() }
    }

    private fun recognize(width: Int, height: Int) {
        val page = motion.pendingId ?: return
        recognizingPage = page
        translating = scope.launch {
            var progress: Job? = null
            var showingProgress = false
            try {
                val blocks = motion.readPage(
                    nowMs = SystemClock::uptimeMillis,
                    capture = ::capture,
                    recognize = readText,
                    samePixels = { first, latest ->
                        withContext(Dispatchers.Default) { first.sameAs(latest) }
                    },
                    release = Bitmap::recycle,
                ) ?: return@launch
                ensureActive()
                if (!motion.current(page)) return@launch
                recognizingPage = null
                discardPending()
                if (blocks.isEmpty()) {
                    motion.noDialogue(page)
                    hint("대사를 찾지 못했어요. 원문 언어를 확인하거나 글씨를 확대해 보세요.", width, height)
                    return@launch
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
                translator.run(blocks) { translated ->
                    if (active && motion.current(page)) {
                        try {
                            lastHint = null
                            showingProgress = false
                            overlay.show(translated, width, height)
                            onStatus("스크롤을 멈추면 다음 대사를 번역합니다.")
                        } catch (_: RuntimeException) {
                            onFailure("다른 앱 위에 표시 권한을 확인해 주세요.")
                        }
                    }
                }
            } catch (_: ComicRateLimited) {
                if (active && motion.current(page)) {
                    if (showingProgress) overlay.hide()
                    hint("잠시 후 화면을 움직여 다시 시도해 주세요.", width, height)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (motion.current(page) || motion.pendingId == page) {
                    onFailure("만화 번역을 중지했습니다. 번역 방식을 확인하고 다시 시작해 주세요.")
                }
            } catch (_: LinkageError) {
                if (motion.current(page)) onFailure("이 기기에서 문자 인식 모델을 열지 못했습니다.")
            } finally {
                if (recognizingPage == page) {
                    recognizingPage = null
                    discardPending()
                }
                progress?.cancel()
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
    }

    private fun invalidate() {
        handler.removeCallbacks(dismissHint)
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
