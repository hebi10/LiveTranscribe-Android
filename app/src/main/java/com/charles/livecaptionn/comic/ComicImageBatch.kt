package com.charles.livecaptionn.comic

import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// Keep one mutable page plus space for ML Kit and its enlarged OCR strip.
// Use the oriented image dimensions so that the output and all OCR coordinates agree.
internal fun comicDecodeSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val scale = minOf(1.0, 1920.0 / minOf(width, height), 8192.0 / maxOf(width, height),
        sqrt(4_800_000.0 / width / height))
    val w = (width * scale).toInt()
    val h = (height * scale).toInt()
    require(w >= 8 && h >= 8)
    return w to h
}

internal enum class ImageResult(val label: String) {
    SAVED("저장 완료"), PARTIAL("일부 번역"), NO_TEXT("글자 없음"),
    ORIGINAL("원문 유지"), NO_KOREAN("한국어 없음"), FAILED("실패");

    val complete get() = this == SAVED || this == ORIGINAL
}
internal enum class ImageEnd { COMPLETE, CANCELLED, EXPIRED, AUTH, BUSY, STORAGE, ENGINE, QUOTA, SETTLEMENT }
internal class ComicQuotaExceeded : java.io.IOException()
internal class ComicUsageConflict : java.io.IOException()
internal class ComicWriteFailure : java.io.IOException()

internal data class ComicImageProgress(
    val total: Int = 0,
    val running: Boolean = false,
    val results: Map<Int, ImageResult> = emptyMap(),
    val currentPage: Int = 0,
    val attempted: Int = 0,
    val planned: Int = total,
    val end: ImageEnd? = null,
) {
    val saved get() = results.values.count { it == ImageResult.SAVED || it == ImageResult.PARTIAL }
    val partial get() = results.values.count { it == ImageResult.PARTIAL }
    val empty get() = results.values.count { it == ImageResult.NO_TEXT }
    val failed get() = results.values.count { it == ImageResult.FAILED }
    val processed get() = results.size
    val problemPages get() = results.filterValues { !it.complete }.keys.sorted()
    val retryPages get() = (1..total).filter { results[it]?.complete != true }
    val selected get() = total > 0 && !running && end == null
    val summary: String get() = buildString {
        if (running && currentPage > 0) append("${currentPage}번 처리 중 · ")
        append("${total}장 중 ${saved}장 저장")
        if (partial > 0) append(" (일부 번역 ${partial}장)")
        if (empty > 0) append(" · 글자를 찾지 못함 ${empty}장")
        for (result in listOf(ImageResult.ORIGINAL, ImageResult.NO_KOREAN)) {
            val count = results.values.count { it == result }
            if (count > 0) append(" · ${result.label} ${count}장")
        }
        if (failed > 0) append(" · 실패 ${failed}장")
        if (end != null && total > processed) append(" · 미처리 ${total - processed}장")
    }
}

/** Scoped to a selection. Retries may run out of order, so use original page numbers. */
internal class ComicImageLanguages {
    private val japanesePages = mutableSetOf<Int>()

    suspend fun translate(
        page: Int, blocks: List<ComicBlock>, translator: ComicTranslation, metered: Boolean,
        display: (List<ComicBlock>) -> Unit,
    ): ComicResult {
        // Each metered original must make its own request even if every line repeats.
        if (metered) translator.clear()
        if (blocks.hasJapaneseDialogue()) japanesePages += page else japanesePages -= page
        return translator.run(blocks, progressive = false,
            previousImageJapanese = page - 1 in japanesePages, display = display)
    }
}

/** Sequential batch. Only the first request for an original reserves a slot on the relay. */
internal class ImageReservations(
    private val ids: List<String>,
    private val remaining: () -> Int?,
    private val finish: suspend (id: String, saved: Boolean) -> Boolean,
) {
    private var id: String? = null
    private var requested = false

    fun begin(page: Int, alreadySaved: Boolean): ImageEnd? {
        val available = remaining() ?: return ImageEnd.SETTLEMENT
        if (!alreadySaved && available <= 0) return ImageEnd.QUOTA
        id = ids[page - 1]
        requested = false
        return null
    }

    fun requestId(): String {
        requested = true
        return checkNotNull(id)
    }

    suspend fun settle(saved: Boolean): Boolean {
        if (!requested) return !saved
        val current = checkNotNull(id)
        requested = false
        // A cancelled job may already have published its PNG. Finish the same reservation
        // before opening another page. The relay treats a repeated finish as idempotent.
        return withContext(NonCancellable) {
            finish(current, saved) || (saved && finish(current, true))
        }
    }
}

/** One-based source positions remain stable even if a previous page could not be translated. */
internal suspend fun runComicImageBatch(
    total: Int,
    report: (ComicImageProgress) -> Unit,
    previous: ComicImageProgress = ComicImageProgress(total),
    meter: ImageReservations? = null,
    process: suspend (Int) -> ImageResult,
): ComicImageProgress {
    require(total == previous.total)
    // Resolve existing saved originals first. A new page may be blocked by the daily limit.
    val pages = if (meter == null) previous.retryPages
        else previous.retryPages.sortedByDescending { previous.results[it] == ImageResult.PARTIAL }
    var state = previous.copy(running = true, end = null, attempted = 0, planned = pages.size)
    fun finish(reason: ImageEnd) = state.copy(running = false, end = reason)
    for (page in pages) {
        currentCoroutineContext().ensureActive()
        val previouslySaved = state.results[page] == ImageResult.PARTIAL
        meter?.begin(page, previouslySaved)?.let { return finish(it) }
        var outcome = ImageResult.FAILED
        val settled: Boolean
        try {
            outcome = process(page)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ComicAuthBlocked) {
            return finish(ImageEnd.AUTH)
        } catch (_: ComicQuotaExceeded) {
            return finish(ImageEnd.QUOTA)
        } catch (_: ComicUsageConflict) {
            return finish(ImageEnd.SETTLEMENT)
        } catch (_: ComicRateLimited) {
            return finish(ImageEnd.BUSY)
        } catch (_: ComicWriteFailure) {
            return finish(ImageEnd.STORAGE)
        } catch (_: Exception) {
            // Keep this page marked as failed and continue after releasing its reservation.
        } finally {
            val saved = outcome == ImageResult.SAVED || (outcome == ImageResult.PARTIAL && !previouslySaved)
            settled = meter?.settle(saved) ?: true
        }
        // A failed retry never invalidates a previously saved, partially translated PNG.
        val keepPartial = previouslySaved && outcome != ImageResult.SAVED
        if (!keepPartial) state = state.copy(results = state.results + (page to outcome))
        state = state.copy(attempted = state.attempted + 1)
        report(state)
        if (!settled) return finish(ImageEnd.SETTLEMENT)
    }
    return finish(ImageEnd.COMPLETE)
}
