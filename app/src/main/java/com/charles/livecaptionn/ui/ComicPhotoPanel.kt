package com.charles.livecaptionn.ui

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.charles.livecaptionn.comic.ComicBookOptions
import com.charles.livecaptionn.comic.ComicImageProgress
import com.charles.livecaptionn.comic.ComicPhoto
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ComicPhotoPanel(
    photos: List<ComicPhoto>, progress: ComicImageProgress, canChange: Boolean,
    arrange: (Int, Int?) -> Unit,
) {
    // Keep only a reference to the current document, never a saved-state copy of its URI.
    var selected by remember { mutableStateOf<Uri?>(null) }
    val index = photos.indexOfFirst { it.source == selected }
    val editable = canChange && progress.selected && progress.results.isEmpty()
    Text(if (editable) "이미지를 눌러 순서를 바꾸거나 선택에서 뺄 수 있습니다."
        else "이미지를 누르면 원본과 저장한 번역본을 확인할 수 있습니다.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        itemsIndexed(photos, key = { _, photo -> photo.source }) { i, photo ->
            val number = i + 1
            val label = when {
                progress.running && progress.currentPage == number -> "처리 중"
                else -> progress.results[number]?.label ?: if (progress.end == null) "" else "미처리"
            }
            Surface(onClick = { selected = photo.source }, shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.width(112.dp).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ComicPicture(photo.saved ?: photo.source, large = false)
                    Text("${number}번 $label", style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
    val photo = photos.getOrNull(index) ?: return
    var translated by remember(photo) { mutableStateOf(photo.saved != null) }
    Dialog(onDismissRequest = { selected = null }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${index + 1} / ${photos.size}장", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { selected = null }) { Text("닫기") }
                }
                if (photo.saved != null) HomeChoices(listOf(false to "원본", true to "번역본"),
                    translated, true) { translated = it }
                Box(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center) {
                    ComicPicture(if (translated) photo.saved ?: photo.source else photo.source, large = true)
                }
                if (editable) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(onClick = { arrange(index, index - 1) }, enabled = index > 0) { Text("앞으로") }
                        TextButton(onClick = { arrange(index, index + 1) }, enabled = index < photos.lastIndex) {
                            Text("뒤로")
                        }
                        TextButton(onClick = { selected = null; arrange(index, null) }) { Text("선택 제외") }
                    }
                }
            }
        }
    }
}

private data class Picture(val bitmap: Bitmap?)

@Composable
private fun ComicPicture(uri: Uri, large: Boolean) {
    val resolver = LocalContext.current.contentResolver
    val picture by produceState<Picture?>(null, uri, large) {
        value = null
        value = withContext(Dispatchers.IO) {
            try {
                Picture(ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    val edge = if (large) 4096.0 else 240.0
                    val ratio = minOf(1.0, edge / maxOf(w, h), sqrt(3_000_000.0 / w / h))
                    decoder.setTargetSize(maxOf(1, (w * ratio).toInt()), maxOf(1, (h * ratio).toInt()))
                })
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                Picture(null)
            }
        }
    }
    val bitmap = picture?.bitmap
    val size = if (large && bitmap != null)
        Modifier.fillMaxWidth().aspectRatio((bitmap.width.toFloat() / bitmap.height).coerceAtLeast(1f / 40f))
    else Modifier.size(96.dp)
    if (bitmap != null) Image(bitmap.asImageBitmap(), null, size)
    else Box(size, contentAlignment = Alignment.Center) {
        Text(if (picture == null) "불러오는 중" else "미리 보기 불가", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun ComicBookSettings(book: ComicBookOptions, enabled: Boolean, change: (ComicBookOptions) -> Unit) {
    var draft by remember { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("읽는 순서", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton(enabled = enabled, onClick = { draft = book.terms }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(if (book.terms.isBlank()) "용어집 추가" else "용어집 편집")
        }
    }
    HomeChoices(listOf(false to "왼쪽부터", true to "오른쪽부터"), book.rightToLeft, enabled) {
        change(book.copy(rightToLeft = it))
    }
    val text = draft ?: return
    val candidate = remember(book, text) { book.copy(terms = text) }
    AlertDialog(onDismissRequest = { draft = null }, title = { Text("이번 작품의 용어집") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("번역된 이름이나 호칭을 기기에서 바꿉니다. 한 줄에 하나씩 최대 20개까지 입력하세요. 앱을 완전히 닫으면 사라집니다.")
                OutlinedTextField(value = text, onValueChange = { if (it.length <= 1400) draft = it },
                    label = { Text("번역된 말=바꿀 말") }, placeholder = { Text("하루토 씨=하루토 군") },
                    minLines = 3, maxLines = 7, isError = !candidate.valid)
                if (!candidate.valid) Text("중복 없이 양쪽에 1~32자씩 입력하세요.",
                    color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && candidate.valid, onClick = { change(candidate); draft = null }) { Text("적용") }
        },
        dismissButton = { TextButton(onClick = { draft = null }) { Text("취소") } })
}
