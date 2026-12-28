package com.charles.livecaptionn.ui

import android.app.Activity
import android.content.Context
import android.media.projection.MediaProjectionManager
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.charles.livecaptionn.LiveCaptionApp
import com.charles.livecaptionn.comic.ComicSession
import com.charles.livecaptionn.comic.ComicStopReason
import com.charles.livecaptionn.comic.ComicImageProgress
import com.charles.livecaptionn.comic.ComicImages
import com.charles.livecaptionn.comic.ImageEnd
import com.charles.livecaptionn.comic.comicSourceChoices
import com.charles.livecaptionn.models.OfflineModelPack
import com.charles.livecaptionn.models.OfflineModelStage
import com.charles.livecaptionn.settings.RecognitionLanguages
import kotlinx.coroutines.launch

private const val PERSONAL_COMIC_NOTICE = "개인 API 키로 인식한 대사와 언어를 OpenAI에 직접 보냅니다. " +
    "내 계정에 사용료가 청구될 수 있습니다. 화면 이미지는 보내지 않습니다."

@Composable
internal fun ComicScreen(
    modifier: Modifier, ui: MainUiState, busy: Boolean, openOverlaySettings: () -> Unit,
    images: ComicImages, imageState: ComicImageProgress,
) {
    val context = LocalContext.current
    val app = (context.applicationContext as LiveCaptionApp).container
    val session by ComicSession.status.collectAsStateWithLifecycle()
    val book by images.book.collectAsStateWithLifecycle()
    val photos by images.pages.collectAsStateWithLifecycle()
    val resized = session.stop?.reason == ComicStopReason.RESIZED
    val pack = OfflineModelPack.COMIC
    val models = app.offlineModels
    val state by models.stateFor(pack).collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val onlineAvailable = app.cloudCaptionClient.isAvailable
    var online by rememberSaveable { mutableStateOf(if (session.active || resized) session.online else onlineAvailable) }
    var source by rememberSaveable { mutableStateOf(session.source) }
    var imageMode by rememberSaveable { mutableStateOf(!session.active && !resized && imageState.total > 0) }
    var confirm by remember { mutableStateOf(false) }
    // Keep the route shown in the consent dialog through the system screen picker.
    var consentedPersonalKey by rememberSaveable { mutableStateOf(false) }
    var consentedDuration by rememberSaveable { mutableStateOf(ui.settings.duration) }
    var requestPending by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val downloading = state.stage == OfflineModelStage.DOWNLOADING
    val ready = state.stage == OfflineModelStage.READY
    val canChange = !session.active && !imageState.running && !busy && !requestPending && !downloading
    val button = Modifier.fillMaxWidth().heightIn(min = 54.dp)
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()

    LaunchedEffect(imageMode, imageState.end) {
        if (!session.active) scroll.scrollTo(0)
    }

    LaunchedEffect(online, session.active, imageState.running) {
        if (!online && !session.active && !imageState.running && !models.isReady(pack)) models.refresh(pack)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            images.select(uris)
            message = if (images.state.value.selected) "" else "이미지를 열 수 없습니다. 다시 선택하세요."
            scope.launch { scroll.scrollTo(0) }
        }
    }
    val pickImages = {
        try {
            picker.launch(arrayOf("image/*"))
        } catch (_: RuntimeException) {
            message = "이미지 선택 화면을 열 수 없습니다."
        }
    }
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (!requestPending) return@rememberLauncherForActivityResult
        requestPending = false
        val grant = result.data
        message = when {
            result.resultCode != Activity.RESULT_OK || grant == null -> "화면 공유를 취소했습니다."
            busy || ComicSession.active || images.running -> "다른 번역을 종료한 뒤 다시 시작해 주세요."
            !Settings.canDrawOverlays(context) -> "다른 앱 위에 표시 권한이 필요합니다."
            online && !app.cloudCaptionClient.accepts(consentedPersonalKey) -> "온라인 번역 설정이 바뀌었습니다. 다시 동의해 주세요."
            !online && !models.isReady(pack) -> "번역 모델을 확인해 주세요."
            else -> {
                ComicSession.start(context, source, online, consentedPersonalKey, consentedDuration, grant, book)
                ""
            }
        }
    }

    Box(modifier, contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 18.dp)) {
            Column(Modifier.weight(1f).verticalScroll(scroll).padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                HomeChoices(listOf(false to "화면 번역", true to "이미지 번역"), imageMode, canChange) {
                    imageMode = it
                    message = ""
                }
                if (imageMode) {
                    ComicImageStatus(imageState, canChange, pickImages)
                    if (photos.isNotEmpty()) ComicPhotoPanel(photos, imageState, canChange, images::arrange)
                    if (imageState.end != null && imageState.retryPages.isNotEmpty()) {
                        OutlinedButton(onClick = images::retry, enabled = canChange, modifier = button) {
                            Text("확인할 ${imageState.retryPages.size}장만 다시 번역")
                        }
                    }
                } else {
                    if (resized) Text("화면 크기가 바뀌어 공유가 끝났습니다. 설정은 유지됩니다. 새 화면을 선택해 주세요.",
                        color = colors.primary, style = MaterialTheme.typography.bodyMedium)
                    ComicSample(source)
                }
                Text("만화 원문", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                HomeChoices(comicSourceChoices.toList(), source, canChange) {
                    source = it
                    message = ""
                }
                if (source == RecognitionLanguages.AUTO) {
                    Text("말풍선마다 일본어·영어·중국어를 구분합니다. 한자 위나 옆의 작은 발음 표기는 본문과 분리해 읽습니다.",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                } else {
                    Text("선택한 언어의 대사만 읽습니다. 영어가 함께 나오면 자동을 선택하세요.",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                Text("한국어 번역", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                HomeChoices(listOf(false to "기기 내 번역", true to "온라인 번역"), online, canChange) {
                    online = it
                    message = ""
                }
                val detail = when {
                    session.active -> session.message
                    busy -> "음성 자막을 종료한 뒤 시작해 주세요."
                    online && !onlineAvailable -> "온라인 번역을 아직 사용할 수 없습니다. 기기 내 번역을 선택해 주세요."
                    online && ui.usesPersonalKey -> PERSONAL_COMIC_NOTICE
                    online -> "이미지는 기기에서 읽고 대사만 번역 서비스를 거쳐 OpenAI로 보냅니다. 공용 서비스에는 Google Play 인증이 필요합니다."
                    downloading -> "모델을 받는 중입니다. 이 화면을 나가면 다운로드가 일시 중지됩니다."
                    ready -> "기기에 저장된 번역 모델을 사용합니다. 화면과 대사는 기기에서 처리합니다."
                    state.stage == OfflineModelStage.ERROR -> state.message ?: "번역 모델을 준비하지 못했습니다."
                    state.stage == OfflineModelStage.CHECKING -> "기기에 있는 번역 모델을 확인하고 있습니다."
                    else -> "처음 한 번 번역 모델을 받습니다. 남은 용량은 " + Formatter.formatFileSize(context,
                        (state.totalBytes - state.downloadedBytes).coerceAtLeast(0)) +
                        "입니다. Wi-Fi 사용을 권장합니다."
                }
                Text(detail, color = if (session.active) colors.primary else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
                ComicBookSettings(book, canChange) { images.book.value = it }
                if (downloading) LinearProgressIndicator(
                    progress = { (state.downloadedBytes.toFloat() / state.totalBytes.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
                if (!imageMode) Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("만화 앱을 전체 화면으로 열어 주세요.", fontWeight = FontWeight.Bold)
                        Text("스크롤을 멈추면 한국어가 말풍선에 표시됩니다. 번역문 위에서도 페이지를 넘기거나 확대할 수 있습니다.",
                            style = MaterialTheme.typography.bodyMedium)
                        Text("메뉴에서 원문과 전체 번역을 볼 수 있습니다. 사용 시간을 끌면 조작창이 이동합니다.",
                            style = MaterialTheme.typography.bodyMedium)
                        Text("빠진 말풍선은 메뉴의 영역 다시 읽기를 누르고 손가락으로 둘러싸세요. 한 번 누르면 선택이 취소됩니다.",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        Text("일시정지 중에는 사용 시간만 멈춥니다. 화면 공유는 ${ui.settings.duration.label} 후 종료됩니다. 조작창, 알림 또는 이 화면에서 먼저 종료할 수 있습니다. 캡처가 제한된 화면은 번역할 수 없습니다.",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                val notice = message.ifBlank { if (session.active || imageMode || resized) "" else session.message }
                if (notice.isNotBlank()) Text(notice, color = colors.primary)
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                when {
                    imageState.running -> OutlinedButton(onClick = images::cancel, modifier = button) {
                        Text("이미지 번역 중단")
                    }
                    session.active -> OutlinedButton(onClick = { ComicSession.stop(context) }, modifier = button) {
                        Text("만화 번역 종료")
                    }
                    downloading -> OutlinedButton(onClick = models::cancel, modifier = button) {
                        Text("다운로드 일시 중지")
                    }
                    imageMode && !imageState.selected -> Button(
                        onClick = pickImages, enabled = canChange, modifier = button
                    ) { Text(if (imageState.end == null) "이미지 선택" else "다른 이미지 선택") }
                    !online && !ready -> Button(onClick = {
                        scope.launch { models.prepare(pack) }
                    }, enabled = canChange && state.stage != OfflineModelStage.CHECKING, modifier = button) {
                        Text(if (state.stage == OfflineModelStage.CHECKING) "모델 확인 중" else "번역 모델 다운로드")
                    }
                    online && !onlineAvailable -> Button(onClick = { online = false }, enabled = canChange, modifier = button) {
                        Text("기기 내 번역으로 전환")
                    }
                    !imageMode && !ui.overlayPermissionGranted -> Button(onClick = openOverlaySettings, enabled = canChange, modifier = button) {
                        Text("다른 앱 위에 표시 허용")
                    }
                    else -> Button(onClick = {
                        consentedPersonalKey = online && ui.usesPersonalKey
                        consentedDuration = ui.settings.duration
                        confirm = true
                    }, enabled = canChange, modifier = button) {
                        Text(when {
                            imageMode -> "${imageState.retryPages.size}장 번역하고 저장"
                            resized -> "화면 다시 선택하고 시작"
                            else -> "만화 번역 시작"
                        },
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(when {
            imageMode -> "이미지 ${imageState.retryPages.size}장을 번역하고 저장할까요?"
            online -> "화면 인식과 대사 전송에 동의할까요?"
            else -> "만화 화면을 읽어도 될까요?"
        }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (imageMode) {
                    Text("선택한 이미지만 읽고, 번역한 이미지는 갤러리의 LiveTranscribe 앨범에 PNG로 저장합니다. 원본은 그대로 남습니다.")
                    if (imageState.partial > 0) Text("일부만 저장한 장은 번역이 모두 끝나면 새 파일로 저장합니다. 이전 파일도 남습니다.")
                } else {
                    Text("만화 앱 하나만 공유해 주세요. 전체 화면을 선택하면 다른 앱과 알림에 있는 글자도 읽힐 수 있습니다.")
                }
                Text(when {
                    !online -> "문자 인식과 번역은 기기에서 처리합니다. 화면 이미지와 대사를 서버로 보내지 않습니다."
                    consentedPersonalKey -> PERSONAL_COMIC_NOTICE
                    else -> "인식된 외국어와 언어 설정, 인증 정보를 번역 서버로 전송합니다. OpenAI에는 번역할 글자와 언어 정보가 전달됩니다. 화면 이미지는 보내지 않습니다."
                })
                Text("문자 인식에는 Google ML Kit를 사용합니다. 기기와 앱 정보, 처리 시간 등 진단 정보가 Google로 전송될 수 있습니다.")
                if (imageMode) {
                    Text("긴 이미지는 구간별로 읽어 한 장으로 저장합니다. 크기나 방향에 따라 축소될 수 있습니다. 최대 ${consentedDuration.label} 동안 처리하며 중단해도 저장한 이미지는 남습니다.")
                } else {
                    Text("마이크는 사용하지 않습니다. 화면과 대사는 파일이나 기록에 저장하지 않습니다. 일시정지 시간을 포함해 ${consentedDuration.label} 후 공유가 종료됩니다.")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                if (imageMode) {
                    message = if (canChange && images.start(source, online, consentedPersonalKey, consentedDuration)) ""
                        else "번역 설정을 확인하고 다시 시작해 주세요."
                    return@TextButton
                }
                val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                requestPending = true
                try {
                    capture.launch(manager.createScreenCaptureIntent())
                } catch (_: RuntimeException) {
                    requestPending = false
                    message = "화면 공유를 시작하지 못했습니다."
                }
            }) { Text(if (imageMode) "동의하고 번역" else "동의하고 화면 선택") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("취소") } })
}

@Composable
private fun ComicImageStatus(state: ComicImageProgress, canChange: Boolean, pickImages: () -> Unit) {
    val title = when {
        state.running -> "이미지 번역 중"
        state.selected && state.results.isNotEmpty() -> "다시 번역할 이미지 ${state.retryPages.size}장"
        state.selected -> "이미지 ${state.total}장 선택됨"
        state.end == null -> "만화 이미지를 여러 장 선택하세요"
        state.end == ImageEnd.COMPLETE && state.saved == state.total && state.partial == 0 -> "저장 완료"
        state.end == ImageEnd.COMPLETE -> "처리 결과"
        else -> "번역 중단"
    }
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    if (state.running) {
        LinearProgressIndicator(progress = { state.attempted.toFloat() / state.planned.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth())
    }
    if (state.running || state.end != null || state.results.isNotEmpty()) Text(state.summary, style = MaterialTheme.typography.bodyMedium)
    val detail = when (state.end) {
        ImageEnd.AUTH -> "온라인 인증을 확인하거나 기기 내 번역으로 다시 시도하세요."
        ImageEnd.BUSY -> "온라인 요청이 많습니다. 잠시 후 다시 시도하세요."
        ImageEnd.STORAGE -> "저장 공간과 사진 저장 설정을 확인하세요."
        ImageEnd.ENGINE -> "이 기기에서 문자 인식이나 번역을 시작할 수 없습니다."
        ImageEnd.CANCELLED -> "중단하기 전에 저장한 이미지는 그대로 남습니다."
        ImageEnd.EXPIRED -> "설정한 번역 시간이 끝났습니다. 저장된 이미지는 갤러리에 남습니다."
        ImageEnd.COMPLETE -> if (state.saved > 0) "갤러리의 LiveTranscribe 앨범에서 확인하세요."
            else if (state.retryPages.isEmpty()) "이름이나 약어만 있어 원문을 유지했습니다. 새 이미지를 저장하지 않았습니다."
            else "저장한 이미지가 없습니다. 원문 언어와 이미지 상태를 확인하세요."
        null -> "말풍선에 한국어를 입혀 갤러리의 LiveTranscribe 앨범에 한 장씩 저장합니다. 화면 공유는 필요하지 않습니다."
    }
    Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (state.selected) {
        OutlinedButton(onClick = pickImages, enabled = canChange, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("다시 선택")
        }
    }
}

@Composable
private fun ComicSample(source: String) {
    val original = when (source) {
        RecognitionLanguages.AUTO, "ja" -> "もう着くよ"
        "zh" -> "快到了。"
        else -> "Almost there."
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("말풍선 미리 보기", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((index, line) in listOf(original, "곧 도착해.").withIndex()) {
                    if (index == 1) Text("→", color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleLarge)
                    Surface(Modifier.weight(1f), color = Color.White, shape = RoundedCornerShape(
                        topStart = 30.dp, topEnd = 30.dp, bottomEnd = 30.dp, bottomStart = 4.dp
                    )) {
                        Text(line, Modifier.padding(horizontal = 8.dp, vertical = 18.dp),
                            textAlign = TextAlign.Center, color = Color(0xff18191e),
                            style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
