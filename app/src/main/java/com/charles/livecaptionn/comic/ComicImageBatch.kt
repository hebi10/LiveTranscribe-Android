package com.charles.livecaptionn.comic

import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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

internal enum class ImageResult { SAVED, PARTIAL, NO_TEXT, FAILED }
internal enum class ImageEnd { COMPLETE, CANCELLED, EXPIRED, AUTH, BUSY, STORAGE, ENGINE }
internal class ComicWriteFailure : java.io.IOException()

internal data class ComicImageProgress(
    val total: Int = 0,
    val running: Boolean = false,
    val saved: Int = 0,
    val partial: Int = 0,
    val empty: Int = 0,
    val failed: Int = 0,
    val problemPages: List<Int> = emptyList(),
    val end: ImageEnd? = null,
) {
    val processed get() = saved + empty + failed
    val selected get() = total > 0 && !running && end == null
    val summary: String get() = buildString {
        if (running) append("${minOf(processed + 1, total)} / ${total}장 처리 중 · ")
        append("${total}장 중 ${saved}장 저장")
        if (partial > 0) append(" (일부 번역 ${partial}장)")
        if (empty > 0) append(" · 대사 없음 ${empty}장")
        if (failed > 0) append(" · 실패 ${failed}장")
        if (problemPages.isNotEmpty()) {
            append("\n확인할 이미지 번호 ").append(problemPages.joinToString(", "))
            if (partial + empty + failed > problemPages.size) append(" 외")
        }
    }
}

/** One-based source positions remain stable even if a previous page could not be translated. */
internal suspend fun runComicImageBatch(
    total: Int,
    report: (ComicImageProgress) -> Unit,
    process: suspend (Int) -> ImageResult,
): ComicImageProgress {
    var state = ComicImageProgress(total, running = true)
    fun finish(reason: ImageEnd) = state.copy(running = false, end = reason)
    for (page in 1..total) {
        currentCoroutineContext().ensureActive()
        val outcome = try {
            process(page)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ComicAuthBlocked) {
            return finish(ImageEnd.AUTH)
        } catch (_: ComicRateLimited) {
            return finish(ImageEnd.BUSY)
        } catch (_: ComicWriteFailure) {
            return finish(ImageEnd.STORAGE)
        } catch (_: Exception) {
            ImageResult.FAILED
        }
        state = when (outcome) {
            ImageResult.SAVED -> state.copy(saved = state.saved + 1)
            ImageResult.PARTIAL -> state.copy(saved = state.saved + 1, partial = state.partial + 1)
            ImageResult.NO_TEXT -> state.copy(empty = state.empty + 1)
            ImageResult.FAILED -> state.copy(failed = state.failed + 1)
        }
        if (outcome != ImageResult.SAVED && state.problemPages.size < 8) {
            state = state.copy(problemPages = state.problemPages + page)
        }
        report(state)
    }
    return finish(ImageEnd.COMPLETE)
}
