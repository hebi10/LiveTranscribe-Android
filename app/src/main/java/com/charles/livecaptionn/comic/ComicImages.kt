package com.charles.livecaptionn.comic

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.charles.livecaptionn.cloud.ComicUsage
import com.charles.livecaptionn.cloud.ComicUsageKind
import com.charles.livecaptionn.cloud.TranslationAccount
import com.charles.livecaptionn.di.AppContainer
import com.charles.livecaptionn.monetization.TimeWallet
import com.charles.livecaptionn.settings.TranslationDuration
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class ComicPhoto(
    val source: Uri,
    val saved: Uri? = null,
    val usageId: String = UUID.randomUUID().toString(),
)

/** Owned by MainViewModel. No persisted URI grants, image paths, OCR text or background restarts. */
internal class ComicImages(
    private val context: Context,
    private val app: AppContainer,
    private val scope: CoroutineScope,
) {
    private val photos = MutableStateFlow<List<ComicPhoto>>(emptyList())
    val pages = photos.asStateFlow()
    val book = MutableStateFlow(ComicBookOptions())
    private var batchId = ""
    private var languages = ComicImageLanguages()
    private val progress = MutableStateFlow(ComicImageProgress())
    val state = progress.asStateFlow()
    val running get() = state.value.running
    private var job: Job? = null

    fun select(uris: List<Uri>) {
        if (running || uris.isEmpty()) return
        val chosen = uris.filter { it.scheme == ContentResolver.SCHEME_CONTENT }.distinct()
        if (chosen.isEmpty()) return
        batchId = UUID.randomUUID().toString()
        languages = ComicImageLanguages()
        photos.value = chosen.map { ComicPhoto(it) }
        progress.value = ComicImageProgress(chosen.size)
    }

    fun arrange(index: Int, target: Int?) {
        if (!state.value.selected || state.value.results.isNotEmpty()) return
        val items = photos.value.toMutableList()
        if (index !in items.indices || (target != null && target !in items.indices)) return
        val item = items.removeAt(index)
        if (target != null) items.add(target, item)
        languages = ComicImageLanguages()
        photos.value = items
        progress.value = ComicImageProgress(items.size)
    }

    fun retry() {
        val prior = state.value
        if (!running && prior.end != null && prior.retryPages.isNotEmpty()) {
            progress.value = prior.copy(end = null, currentPage = 0, attempted = 0, planned = prior.retryPages.size)
        }
    }

    fun cancel() {
        job?.cancel()
    }

    fun start(source: String, duration: TranslationDuration): Boolean {
        val runtime = app.runtimeStore.state.value
        val prior = state.value
        if (!prior.selected || prior.retryPages.isEmpty() || source !in comicSourceChoices ||
            ComicSession.active || runtime.running || runtime.stopping) return false
        if (!app.cloudCaptionClient.isAvailable) return false

        val account = app.cloudCaptionClient.captureAccount()
        val options = book.value
        progress.value = prior.copy(running = true)
        job = scope.launch {
            try {
                progress.value = withTimeoutOrNull(duration.millis) {
                    withContext(Dispatchers.IO) { process(prior, source, options, account) }
                } ?: state.value.copy(running = false, end = ImageEnd.EXPIRED)
            } catch (cancelled: CancellationException) {
                progress.value = state.value.copy(running = false, end = ImageEnd.CANCELLED)
                throw cancelled
            } catch (_: LinkageError) {
                progress.value = state.value.copy(running = false, end = ImageEnd.ENGINE)
            } catch (_: Exception) {
                progress.value = state.value.copy(running = false, end = ImageEnd.ENGINE)
            }
        }
        return true
    }

    private suspend fun process(
        prior: ComicImageProgress, source: String, options: ComicBookOptions, account: TranslationAccount?,
    ): ComicImageProgress = coroutineScope {
        val meter = account?.let { owner ->
            ImageReservations(photos.value.map { it.usageId }, {
                TimeWallet.state.value.images.takeIf { owner.valid }
            }) { id, saved ->
                withContext(Dispatchers.Main.immediate) {
                    owner.valid && TimeWallet.usage("image/finish", id, saved) && owner.valid
                }
            }
        }
        val translator = ComicTranslation(source) { language, texts ->
            val usage = account?.let {
                ComicUsage(it, ComicUsageKind.IMAGE, checkNotNull(meter).requestId())
            }
            app.cloudCaptionClient.translateComic(language, texts, usage)
        }
        try {
            ComicOcr(source, fullPage = true).use { ocr ->
                runComicImageBatch(prior.total, { progress.value = it }, prior, meter) { page ->
                    progress.value = state.value.copy(currentPage = page)
                    val input = photos.value[page - 1]
                    ComicPageImage.open(context.contentResolver, input.source).use { image ->
                        currentCoroutineContext().ensureActive()
                        val blocks = image.read(if (page in prior.results) ocr::readDetailed else ocr::read)
                            .comicReadingOrder(options.rightToLeft)
                        if (blocks.isEmpty()) return@runComicImageBatch if (image.hasUnresolvedSeams)
                            ImageResult.FAILED else ImageResult.NO_TEXT
                        var translated = emptyList<ComicBlock>()
                        val result = languages.translate(page, blocks, translator, meter != null) { translated = it }
                        if (translated.isEmpty()) return@runComicImageBatch when {
                            image.hasUnresolvedSeams -> ImageResult.FAILED
                            result.untranslated == 0 && result.retained > 0 -> ImageResult.ORIGINAL
                            result.nonKorean > 0 -> ImageResult.NO_KOREAN
                            else -> ImageResult.FAILED
                        }
                        // Keep the previous partial PNG until this attempt recovers every missing line.
                        val partial = result.untranslated > 0 || image.hasUnresolvedSeams
                        if (partial && input.saved != null) return@runComicImageBatch ImageResult.PARTIAL
                        currentCoroutineContext().ensureActive()
                        if (account?.valid == false) throw ComicAuthBlocked()
                        val saved = try {
                            image.save(context, options.letter(translated), batchId, page)
                        } catch (_: java.io.IOException) {
                            throw ComicWriteFailure()
                        } catch (_: SecurityException) {
                            throw ComicWriteFailure()
                        }
                        photos.value = photos.value.toMutableList().apply { set(page - 1, input.copy(saved = saved)) }
                        if (partial) ImageResult.PARTIAL else ImageResult.SAVED
                    }
                }
            }
        } finally {
            translator.clear()
        }
    }
}
