package com.charles.livecaptionn.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.charles.livecaptionn.service.PlaybackStage
import com.charles.livecaptionn.speech.PLAYBACK_HELP
import com.charles.livecaptionn.speech.PLAYBACK_WAITING_HINT
import com.charles.livecaptionn.overlay.OverlayScrollPosition
import com.charles.livecaptionn.settings.CaptionDisplayMode
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.settings.CorrectionHighlightPalette
import com.charles.livecaptionn.settings.RecognitionLanguages

private val CaptionReaderSaver = listSaver<CaptionReadingState, Any>(
    save = { state ->
        val p = state.position
        listOf(state.followingLatest, p != null, p?.rowId ?: -1L, p?.offsetFromRowTop ?: 0,
            p?.absoluteY ?: 0, p?.textOffset ?: -1, p?.source ?: false, p?.offsetFromLineTop ?: 0, state.sessionId)
    },
    restore = { values ->
        CaptionReadingState(if (values[1] as Boolean) OverlayScrollPosition(
            (values[2] as Long).takeIf { it != -1L }, values[3] as Int, values[4] as Int,
            (values[5] as Int).takeIf { it >= 0 }, values[6] as Boolean, values[7] as Int) else null,
            values[0] as Boolean, values[8] as Long)
    }
)

@Composable
fun CaptionScreen(
    ui: MainUiState,
    onPauseResume: () -> Unit,
    onStop: () -> Unit,
    onSettings: () -> Unit,
    onChooseApp: () -> Unit,
    onSplitHelp: () -> Unit,
    onReadingFocusChange: (Boolean) -> Unit,
    onTextSizeChange: (Float) -> Unit,
    onDisplayModeChange: (CaptionDisplayMode) -> Unit,
    onStart: () -> Unit,
    onAcceptLanguage: (String) -> Unit,
    onDismissLanguage: () -> Unit,
    modifier: Modifier = Modifier,
    startPending: Boolean = false,
    reviewOnly: Boolean = false,
    onDismissError: () -> Unit = onSettings,
    onReconnect: () -> Unit = {},
) {
    val displaySettings = if (reviewOnly) ui.settings.copy(
        captionDisplayMode = CaptionDisplayMode.CHAT,
        readingFocusMode = false
    ) else ui.settings
    val presentation = splitCaptionPresentation(ui.runtime, displaySettings, startPending)
    val messages = presentation.messages
    val reader = rememberSaveable(saver = CaptionReaderSaver) { CaptionReadingState(sessionId = ui.runtime.sessionId) }
    var readingView by remember { mutableStateOf<CaptionReadingView?>(null) }
    var following by remember { mutableStateOf(reader.followingLatest) }
    if (reader.bindSession(ui.runtime.sessionId)) following = true
    var showMore by rememberSaveable { mutableStateOf(false) }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    val running = ui.runtime.running
    val stopping = ui.runtime.stopping
    val busy = running || stopping || startPending
    val currentTask = if (running || stopping || messages.isNotEmpty()) ui.runtime.captionTask else ui.settings.task
    val captionAction = if (currentTask == CaptionTask.TRANSCRIBE) "자막" else "번역"
    val focusCaption = displaySettings.readingFocusMode && displaySettings.captionDisplayMode == CaptionDisplayMode.CAPTIONS
    val offerReconnect = !reviewOnly && !busy && ui.canReconnect
    val retryLive = !reviewOnly && !startPending && ui.runtime.canReconnect
    val status = when {
        reviewOnly -> "마지막 자막"
        offerReconnect -> "연결 끊김"
        else -> presentation.status
    }
    val timers = ui.runtime.meteredTimes?.takeUnless { reviewOnly }
    val silent = status == PLAYBACK_WAITING_HINT
    val guide = when {
        reviewOnly -> null
        retryLive -> "소리는 감지됐지만 자막 응답이 늦습니다. 대사가 계속된다면 다시 연결해 보세요."
        silent -> PLAYBACK_HELP
        ui.runtime.playbackGuide == PlaybackStage.PREPARING.label ->
            "준비 완료가 표시된 뒤 재생하세요. 연결 중에는 첫 대사를 놓칠 수 있습니다."
        else -> null
    }
    val notice = listOfNotNull(when {
        presentation.reconnecting -> "인터넷 연결을 확인하세요. 연결되면 자막이 자동으로 이어집니다."
        guide != null -> guide
        else -> ui.runtime.actionableNotice?.takeUnless { it == status || it == "연결 복구 중" }
    }, timers, ui.runtime.restartNotice,
        ui.runtime.information).distinct().joinToString("\n\n")
    val suggestion = ui.runtime.suggestedLanguageCode
    // Regular timing updates remain in the details dialog. They aren't user alerts.
    val needsAttention = !ui.runtime.actionableNotice.isNullOrBlank() || !ui.runtime.restartNotice.isNullOrBlank() ||
        !ui.runtime.infoMessage.isNullOrBlank() || ui.runtime.skippedTranslations > 0 || ui.runtime.skippedSpeechSegments > 0
    val foreground = MaterialTheme.colorScheme.onSurface.toArgb()
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val correctionColor = CorrectionHighlightPalette.colorInt(ui.settings.correctionHighlightColor,
        lightBackground = MaterialTheme.colorScheme.background.luminance() > 0.5f)

    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // Keep the background edge-to-edge; only content avoids bars/cutouts.
        // Inset padding consumes only what the ancestor has not already handled.
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val compact = isSplitCaptionCompact(maxWidth.value, maxHeight.value)
            val fontScale = LocalDensity.current.fontScale
            val shortWindow = if (fontScale > 1.3f) maxHeight < 260.dp else maxHeight < 212.dp
            val split = (LocalContext.current as? Activity)?.isInMultiWindowMode == true
            val pickerFits = showSplitPickerBar(maxWidth.value, maxHeight.value, fontScale)
            val showLatest = !following && messages.isNotEmpty() && (reviewOnly || maxHeight >= 178.dp)
            val showStopInHeader = busy && shortWindow && !reviewOnly
            val startOrPrepare = if (ui.canStart) onStart else onSettings
            val startLabel = if (ui.canStart) ui.homeAction(startPending).homeLabel else "시작 준비"
            val stopLabel = if (startPending) "시작 취소" else "종료"
            val sideInset = if (compact) 12.dp else 20.dp
            val showBack = reviewOnly || !busy
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 56.dp)
                    .padding(start = if (showBack) 4.dp else sideInset, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (showBack) IconButton(onClick = onSettings, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "홈으로")
                    }
                    Row(
                        Modifier.weight(1f).heightIn(min = 48.dp)
                            .clickable(onClickLabel = "상태와 알림 보기", role = Role.Button) { showDetails = true }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        when {
                            presentation.reconnecting || startPending || stopping ->
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            silent || needsAttention || suggestion != null ->
                                Icon(Icons.AutoMirrored.Outlined.HelpOutline,
                                    contentDescription = if (suggestion != null) "언어 전환 추천" else "알림 보기",
                                    modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            busy -> Box(Modifier.size(8.dp).background(
                                if (presentation.paused) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.primary, CircleShape))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = if (compact || busy) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleMedium,
                                color = if (busy) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                fontWeight = if (busy) FontWeight.Medium else FontWeight.SemiBold,
                                maxLines = if (shortWindow) 2 else 3, overflow = TextOverflow.Ellipsis)
                            if (timers != null) {
                                Text(timers, style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (!reviewOnly) {
                        if (busy && !startPending && !stopping) {
                            if (presentation.paused && !shortWindow) {
                                Button(onClick = onPauseResume, modifier = Modifier.heightIn(min = 48.dp),
                                    contentPadding = PaddingValues(horizontal = 16.dp)) { Text("재개") }
                            } else IconButton(onClick = onPauseResume, modifier = Modifier.size(48.dp)) {
                                Icon(if (presentation.paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                                    contentDescription = if (presentation.paused) "재개" else "$captionAction 일시정지")
                            }
                        }
                        if (showStopInHeader) IconButton(onClick = onStop, enabled = !stopping,
                            modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.Stop, contentDescription = if (startPending) stopLabel else "$captionAction 종료")
                        }
                        if (!busy) IconButton(onClick = onSplitHelp, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = "분할 화면 안내")
                        }
                        IconButton(onClick = { showMore = true }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.MoreVert, contentDescription = "자막 설정 및 더 보기")
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (messages.isEmpty()) {
                        Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(sideInset),
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            if (guide != null) {
                                Text(guide, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (reviewOnly) {
                                Text("남아 있는 자막이 없습니다", textAlign = TextAlign.Center)
                            } else if (!split) {
                                OutlinedButton(onClick = onChooseApp,
                                    modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth().heightIn(min = 52.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)) {
                                    if (pickerFits) Icon(Icons.Outlined.Apps, contentDescription = null,
                                        modifier = Modifier.padding(end = 8.dp).size(20.dp))
                                    Text("함께 볼 앱 선택",
                                        if (pickerFits) Modifier else Modifier.fillMaxWidth(),
                                        textAlign = TextAlign.Center)
                                }
                                Text("두 화면의 경계선을 끌어 크기를 조절하세요",
                                    textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else if (guide == null && !presentation.reconnecting && !presentation.paused && !stopping) {
                                Text(if (busy) "음성이 인식되면 자막이 여기에 표시됩니다."
                                    else "두 화면의 경계선을 끌어 크기를 조절하세요",
                                    style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    } else {
                        AndroidView(
                            factory = { context -> CaptionReadingView(context, reader).also { readingView = it } },
                            modifier = Modifier.fillMaxSize(),
                            update = { view ->
                                view.onFollowingChanged = { following = it }
                                view.render(messages, false,
                                    displaySettings.textSizeSp, foreground, secondary, correctionColor,
                                    focusReading = focusCaption, recent = displaySettings.captionDisplayMode == CaptionDisplayMode.CAPTIONS)
                            }
                        )
                    }
                }
                if (showLatest) {
                    TextButton(onClick = { readingView?.showLatest() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(if (compact || fontScale > 1.3f) "최신 자막으로 이동" else "이전 자막 읽는 중 · 최신 자막으로 이동",
                            textAlign = TextAlign.Center)
                    }
                }
                if (retryLive || silent) {
                    Row(Modifier.widthIn(max = 600.dp).fillMaxWidth()
                        .padding(horizontal = sideInset, vertical = if (compact) 4.dp else 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (!showStopInHeader) {
                            OutlinedButton(onClick = onStop, modifier = Modifier.heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp)) { Text(stopLabel) }
                        }
                        Button(onClick = { if (retryLive) onReconnect() else showDetails = true },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text(if (retryLive) "다시 연결" else "소리 확인", textAlign = TextAlign.Center)
                        }
                    }
                } else if (!reviewOnly && !showStopInHeader) {
                    val actionModifier = Modifier.widthIn(max = 600.dp).fillMaxWidth()
                        .padding(horizontal = sideInset, vertical = if (compact) 6.dp else 12.dp)
                        .heightIn(min = 52.dp)
                    if (busy) {
                        OutlinedButton(onClick = onStop, enabled = !stopping, modifier = actionModifier,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
                            Text(stopLabel, style = MaterialTheme.typography.titleMedium)
                        }
                    } else if (offerReconnect) {
                        Row(actionModifier, horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = onDismissError, modifier = Modifier.heightIn(min = 52.dp),
                                contentPadding = PaddingValues(horizontal = 18.dp)) { Text("종료") }
                            Button(onClick = onStart, modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp)) { Text(startLabel) }
                        }
                    } else {
                        Button(onClick = startOrPrepare, modifier = actionModifier) {
                            Text(startLabel, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
    }
    if (showMore && !reviewOnly) AlertDialog(
        onDismissRequest = { showMore = false },
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("자막 보기") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Text("분할 화면", style = MaterialTheme.typography.labelLarge)
                if (!following && messages.isNotEmpty()) TextButton(
                    onClick = { readingView?.showLatest(); showMore = false }, modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("최신 자막으로 이동") }
                TextButton(onClick = { showMore = false; onChooseApp() }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("함께 볼 앱 선택")
                }
                TextButton(onClick = { showMore = false; onSplitHelp() }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("분할 화면 안내")
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Text("자막 표시", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value = ui.settings.readingFocusMode, role = Role.Switch,
                            onValueChange = onReadingFocusChange),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("시청 집중 모드", Modifier.weight(1f))
                    Switch(checked = ui.settings.readingFocusMode, onCheckedChange = null)
                }
                Text("읽기 방식", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                CaptionReadOption("최근 자막", if (ui.settings.readingFocusMode) "집중 모드 · 최신 1개 구간" else "최근 2개 구간", ui.settings.captionDisplayMode == CaptionDisplayMode.CAPTIONS) {
                    onDisplayModeChange(CaptionDisplayMode.CAPTIONS)
                }
                CaptionReadOption("자막 목록", "최대 40개 구간", ui.settings.captionDisplayMode == CaptionDisplayMode.CHAT) {
                    onDisplayModeChange(CaptionDisplayMode.CHAT)
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Text("글자 크기 · ${ui.settings.textSizeSp.toInt()}", Modifier.padding(top = 16.dp))
                Slider(value = ui.settings.textSizeSp.coerceIn(14f, 40f), onValueChange = onTextSizeChange,
                    valueRange = 14f..40f, modifier = Modifier.heightIn(min = 48.dp))
                TextButton(onClick = { showMore = false; showDetails = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("상태와 알림")
                }
                TextButton(onClick = { showMore = false; onSettings() }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("언어 및 전체 설정")
                }
            }
        },
        confirmButton = { TextButton(onClick = { showMore = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("닫기") } }
    )
    if (showDetails) AlertDialog(
        onDismissRequest = { showDetails = false }, shape = MaterialTheme.shapes.extraLarge, title = { Text(status) },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Text(notice.ifBlank {
                    if (!busy && messages.isNotEmpty()) {
                        "종료한 세션의 자막입니다. 새 음성을 전송하지 않습니다."
                    } else {
                        val processing = "동의한 음성은 앱 번역 서버를 거쳐 OpenAI로 전송합니다."
                        "$processing 함께 볼 앱을 선택해도 캡처 대상이 그 앱으로 제한되지는 않습니다."
                    }
                })
                if (suggestion != null) {
                    Text("${RecognitionLanguages.koreanLabel(suggestion)} 음성으로 전환할까요?", Modifier.padding(top = 16.dp))
                    TextButton(onClick = { onAcceptLanguage(suggestion); showDetails = false },
                        enabled = !stopping, modifier = Modifier.heightIn(min = 48.dp)) { Text("추천 언어로 전환") }
                    TextButton(onClick = { onDismissLanguage(); showDetails = false },
                        enabled = !stopping, modifier = Modifier.heightIn(min = 48.dp)) { Text("현재 언어 유지") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showDetails = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("닫기") } }
    )
}

@Composable
private fun CaptionReadOption(label: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(label)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
