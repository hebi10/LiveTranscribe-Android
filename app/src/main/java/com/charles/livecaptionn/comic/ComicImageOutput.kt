package com.charles.livecaptionn.comic

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import java.io.IOException
import java.io.OutputStream

/** Draw directly into the caller's decoded page. Never reopen the selected document for writing. */
internal fun saveComicImage(
    context: Context,
    bitmap: Bitmap,
    translated: List<ComicBlock>,
    batchId: String,
    page: Int,
): Uri {
    drawComicImage(bitmap, translated)
    return publishComicPng(context, batchId, page) { stream ->
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) throw IOException("PNG encoding failed")
    }
}

/** Only completed pages become visible to other apps, even when storage fills during a batch. */
internal fun publishComicPng(
    context: Context,
    batchId: String,
    page: Int,
    write: (OutputStream) -> Unit,
): Uri {
    require(page > 0 && batchId.matches(Regex("[A-Za-z0-9_-]+")))
    val resolver = context.contentResolver
    val images = Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val details = ContentValues().apply {
        put(Media.DISPLAY_NAME, "LiveTranscribe_${batchId}_${page.toString().padStart(4, '0')}.png")
        put(Media.MIME_TYPE, "image/png")
        put(Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/LiveTranscribe/")
        put(Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(images, details) ?: throw IOException("Cannot create image")
    try {
        val stream = resolver.openOutputStream(uri, "w") ?: throw IOException("Cannot open image")
        stream.use(write)
        val ready = ContentValues().apply { put(Media.IS_PENDING, 0) }
        if (resolver.update(uri, ready, null, null) != 1) throw IOException("Cannot publish image")
        return uri
    } catch (failure: Throwable) {
        try {
            resolver.delete(uri, null, null)
        } catch (cleanup: Exception) {
            failure.addSuppressed(cleanup)
        }
        throw failure
    }
}
