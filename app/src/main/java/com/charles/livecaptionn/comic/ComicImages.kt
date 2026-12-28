package com.charles.livecaptionn.comic

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.charles.livecaptionn.di.AppContainer
import com.charles.livecaptionn.models.OfflineModelPack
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

/** Owned by MainViewModel. No persisted URI grants, image paths, OCR text or background restarts. */
internal class ComicImages(
    private val context: Context,
    private val app: AppContainer,
    private val scope: CoroutineScope,
) {
    private var selection = emptyList<Uri>()
    private val progress = MutableStateFlow(ComicImageProgress())
    val state = progress.asStateFlow()
    val running get() = state.value.running
    private var job: Job? = null

    fun select(uris: List<Uri>) {
        if (running || uris.isEmpty()) return
        selection = uris.filter { it.scheme == ContentResolver.SCHEME_CONTENT }.distinct()
        progress.value = ComicImageProgress(selection.size)
    }

    fun cancel() {
        job?.cancel()
    }

    fun start(source: String, online: Boolean, personal: Boolean, duration: TranslationDuration): Boolean {
        val runtime = app.runtimeStore.state.value
        if (running || selection.isEmpty() || source !in comicSourceChoices ||
            ComicSession.active || runtime.running || runtime.stopping) return false
        if (online && !app.cloudCaptionClient.accepts(personal)) return false
        if (!online && (personal || !app.offlineModels.isReady(OfflineModelPack.COMIC))) return false

        val inputs = selection
        selection = emptyList()
        progress.value = ComicImageProgress(inputs.size, running = true)
        job = scope.launch {
            try {
                progress.value = withTimeoutOrNull(duration.millis) {
                    withContext(Dispatchers.IO) { process(inputs, source, online, personal) }
                } ?: state.value.copy(running = false, end = ImageEnd.EXPIRED)
            } catch (cancelled: CancellationException) {
                progress.value = state.value.copy(running = false, end = ImageEnd.CANCELLED)
                throw cancelled
            } catch (_: LinkageError) {
                progress.value = state.value.copy(running = false, end = ImageEnd.ENGINE)
            } catch (_: Exception) {
                progress.value = state.value.copy(running = false, end = ImageEnd.ENGINE)
            } finally {
                if (!online) app.translationRepository.close()
            }
        }
        return true
    }

    private suspend fun process(
        inputs: List<Uri>, source: String, online: Boolean, personal: Boolean,
    ): ComicImageProgress = coroutineScope {
        val id = UUID.randomUUID().toString()
        val translator = if (online) {
            ComicTranslation(true, source) { language, texts ->
                app.cloudCaptionClient.translateComic(language, texts, personal)
            }
        } else offlineComicTranslation(this, app.translationRepository, source)
        try {
            ComicOcr(source, fullPage = true).use { ocr ->
                runComicImageBatch(inputs.size, { progress.value = it }) { page ->
                    val bitmap = decodeComicImage(context.contentResolver, inputs[page - 1])
                    try {
                        currentCoroutineContext().ensureActive()
                        val blocks = ocr.read(bitmap)
                        if (blocks.isEmpty()) return@runComicImageBatch ImageResult.NO_TEXT
                        var translated = emptyList<ComicBlock>()
                        val result = translator.run(blocks, progressive = false) { translated = it }
                        if (translated.isEmpty()) return@runComicImageBatch ImageResult.FAILED
                        currentCoroutineContext().ensureActive()
                        try {
                            saveComicImage(context, bitmap, translated, id, page)
                        } catch (_: java.io.IOException) {
                            throw ComicWriteFailure()
                        } catch (_: SecurityException) {
                            throw ComicWriteFailure()
                        }
                        if (result.untranslated > 0) ImageResult.PARTIAL else ImageResult.SAVED
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        } finally {
            translator.clear()
        }
    }
}

internal fun decodeComicImage(resolver: ContentResolver, uri: Uri): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        val (width, height) = comicDecodeSize(info.size.width, info.size.height)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.isMutableRequired = true
        decoder.setTargetSize(width, height)
    }
