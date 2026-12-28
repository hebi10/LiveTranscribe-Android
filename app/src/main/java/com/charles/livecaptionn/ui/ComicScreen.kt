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
import com.charles.livecaptionn.comic.comicSourceChoices
import com.charles.livecaptionn.models.OfflineModelPack
import com.charles.livecaptionn.models.OfflineModelStage
import com.charles.livecaptionn.settings.RecognitionLanguages
import kotlinx.coroutines.launch

private const val PERSONAL_COMIC_NOTICE = "개인 API 키로 인식한 대사와 언어를 OpenAI에 직접 보냅니다. " +
    "내 계정에 사용료가 청구될 수 있습니다. 화면 이미지는 보내지 않습니다."

@Composable
internal fun ComicScreen(
    modifier: Modifier, ui: MainUiState, busy: Boolean, openOverlaySettings: () -> Unit
) {
    val context = LocalContext.current
    val app = (context.applicationContext as LiveCaptionApp).container
    val session by ComicSession.status.collectAsStateWithLifecycle()
    val pack = OfflineModelPack.COMIC
    val models = app.offlineModels
    val state by models.stateFor(pack).collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val onlineAvailable = app.cloudCaptionClient.isAvailable
    var online by rememberSaveable { mutableStateOf(if (session.active) session.online else onlineAvailable) }
    var source by rememberSaveable { mutableStateOf(session.source) }
    var confirm by remember { mutableStateOf(false) }
    // Keep the route shown in the consent dialog through the system screen picker.
    var consentedPersonalKey by rememberSaveable { mutableStateOf(false) }
    var requestPending by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val downloading = state.stage == OfflineModelStage.DOWNLOADING
    val ready = state.stage == OfflineModelStage.READY
    val canChange = !session.active && !busy && !requestPending && !downloading
    val button = Modifier.fillMaxWidth().heightIn(min = 54.dp)
    val colors = MaterialTheme.colorScheme

    LaunchedEffect(online, session.active) {
        if (!online && !session.active && !models.isReady(pack)) models.refresh(pack)
    }
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (!requestPending) return@rememberLauncherForActivityResult
        requestPending = false
        val grant = result.data
        message = when {
            result.resultCode != Activity.RESULT_OK || grant == null -> "화면 공유를 취소했습니다."
            busy || ComicSession.active -> "다른 번역을 종료한 뒤 다시 시작해 주세요."
            !Settings.canDrawOverlays(context) -> "다른 앱 위에 표시 권한이 필요합니다."
            online && !app.cloudCaptionClient.accepts(consentedPersonalKey) -> "온라인 번역 설정이 바뀌었습니다. 다시 동의해 주세요."
            !online && !models.isReady(pack) -> "번역 모델을 확인해 주세요."
            else -> {
                ComicSession.start(context, source, online, consentedPersonalKey, grant)
                ""
            }
        }
    }

    Box(modifier, contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 18.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                ComicSample(source)
                Text("만화 원문", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                HomeChoices(comicSourceChoices.toList(), source, canChange) {
                    source = it
                    message = ""
                }
                if (source == RecognitionLanguages.AUTO) {
                    Text("말풍선별로 일본어·영어·중국어를 구분합니다. 한자만 나와 번역이 어색하면 원문 언어를 직접 선택하세요.",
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
                    online -> "화면은 기기에서 읽습니다. 인식한 대사만 번역 서비스를 거쳐 OpenAI로 보냅니다."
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
                if (downloading) LinearProgressIndicator(
                    progress = { (state.downloadedBytes.toFloat() / state.totalBytes.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
                Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("만화 앱을 전체 화면으로 열어 주세요.", fontWeight = FontWeight.Bold)
                        Text("스크롤을 멈추면 한국어가 말풍선에 표시됩니다. 번역문 위에서도 페이지를 넘기거나 확대할 수 있습니다.",
                            style = MaterialTheme.typography.bodyMedium)
                        Text("사용 시간을 누르면 다시 번역과 공유 종료가 열립니다. 번역이 길면 전체 번역 보기를 누르세요. 시간을 끌어 조작창을 옮길 수 있습니다.",
                            style = MaterialTheme.typography.bodyMedium)
                        Text("대사가 빠졌다면 다시 번역을 누르세요. 작은 글자를 확대해 다시 읽고, 새로 찾은 대사와 미번역 대사를 먼저 처리합니다.",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        Text("일시정지 중에는 사용 시간만 멈춥니다. 공유는 30분 후 끝나며 알림이나 이 화면에서도 종료할 수 있습니다. 캡처가 제한된 화면은 번역할 수 없습니다.",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                val notice = message.ifBlank { if (session.active) "" else session.message }
                if (notice.isNotBlank()) Text(notice, color = colors.primary)
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                when {
                    session.active -> OutlinedButton(onClick = { ComicSession.stop(context) }, modifier = button) {
                        Text("만화 번역 종료")
                    }
                    downloading -> OutlinedButton(onClick = models::cancel, modifier = button) {
                        Text("다운로드 일시 중지")
                    }
                    !online && !ready -> Button(onClick = {
                        scope.launch { models.prepare(pack) }
                    }, enabled = canChange && state.stage != OfflineModelStage.CHECKING, modifier = button) {
                        Text(if (state.stage == OfflineModelStage.CHECKING) "모델 확인 중" else "번역 모델 다운로드")
                    }
                    online && !onlineAvailable -> Button(onClick = { online = false }, enabled = canChange, modifier = button) {
                        Text("기기 내 번역으로 전환")
                    }
                    !ui.overlayPermissionGranted -> Button(onClick = openOverlaySettings, enabled = canChange, modifier = button) {
                        Text("다른 앱 위에 표시 허용")
                    }
                    else -> Button(onClick = {
                        consentedPersonalKey = online && ui.usesPersonalKey
                        confirm = true
                    }, enabled = canChange, modifier = button) {
                        Text("만화 번역 시작", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(if (online) "화면 인식과 대사 전송에 동의할까요?" else "만화 화면을 읽어도 될까요?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("만화 앱 하나만 공유해 주세요. 전체 화면을 선택하면 다른 앱과 알림에 있는 글자도 읽힐 수 있습니다.")
                Text(when {
                    !online -> "문자 인식과 번역은 기기에서 처리합니다. 화면 이미지와 대사를 서버로 보내지 않습니다."
                    consentedPersonalKey -> PERSONAL_COMIC_NOTICE
                    else -> "인식된 외국어와 언어 설정, 인증 정보를 번역 서버로 전송합니다. OpenAI에는 번역할 글자와 언어 정보가 전달됩니다. 화면 이미지는 보내지 않습니다."
                })
                Text("문자 인식에는 Google ML Kit를 사용합니다. 기기와 앱 정보, 처리 시간 등 진단 정보가 Google로 전송될 수 있습니다.")
                Text("마이크는 사용하지 않습니다. 화면과 대사는 파일이나 기록에 저장하지 않습니다. 30분 후 공유가 종료됩니다.")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                requestPending = true
                try {
                    capture.launch(manager.createScreenCaptureIntent())
                } catch (_: RuntimeException) {
                    requestPending = false
                    message = "화면 공유를 시작하지 못했습니다."
                }
            }) { Text("동의하고 화면 선택") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("취소") } })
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
