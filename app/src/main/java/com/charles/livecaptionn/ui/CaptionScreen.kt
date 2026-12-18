package com.charles.livecaptionn.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import com.charles.livecaptionn.settings.CorrectionHighlightPalette
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.charles.livecaptionn.overlay.OverlayScrollPosition
import com.charles.livecaptionn.overlay.visibleOverlayMessages
import com.charles.livecaptionn.service.buildOverlayUiState
import com.charles.livecaptionn.service.CaptionPhase
import com.charles.livecaptionn.settings.CaptionDisplayMode
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionTask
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
    onShowOriginalChange: (Boolean) -> Unit,
    onReadingFocusChange: (Boolean) -> Unit,
    onTextSizeChange: (Float) -> Unit,
    onDisplayModeChange: (CaptionDisplayMode) -> Unit,
    onStart: () -> Unit,
    onAcceptLanguage: (String) -> Unit,
    onDismissLanguage: () -> Unit,
    startPending: Boolean = false,
    reviewOnly: Boolean = false,
    modifier: Modifier = Modifier
) {
    val displaySettings = if (reviewOnly) ui.settings.copy(
        captionDisplayMode = CaptionDisplayMode.CHAT,
        readingFocusMode = false
    ) else ui.settings
    val presentation = buildOverlayUiState(ui.runtime, displaySettings)
    val messages = visibleOverlayMessages(presentation)
    val reader = rememberSaveable(saver = CaptionReaderSaver) { CaptionReadingState(sessionId = ui.runtime.sessionId) }
    var readingView by remember { mutableStateOf<CaptionReadingView?>(null) }
    var following by remember { mutableStateOf(reader.followingLatest) }
    if (reader.bindSession(ui.runtime.sessionId)) following = true
    var showMore by rememberSaveable { mutableStateOf(false) }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    val running = ui.runtime.running
    val stopping = ui.runtime.stopping
    val busy = running || startPending
    val currentTask = if (running || stopping || messages.isNotEmpty()) ui.runtime.captionTask else ui.settings.task
    val currentEngine = if (running || stopping || messages.isNotEmpty()) ui.runtime.processingEngine
        else ui.settings.processingEngine
    val captionAction = if (currentTask == CaptionTask.TRANSCRIBE) "자막" else "번역"
    val pairedOriginal = currentTask == CaptionTask.TRANSLATE
    val focusCaption = displaySettings.readingFocusMode && displaySettings.captionDisplayMode == CaptionDisplayMode.CAPTIONS
    val startAction = if (ui.settings.task == CaptionTask.TRANSCRIBE) "자막 시작" else "번역 시작"
    val remaining = presentation.remainingClock?.takeUnless { reviewOnly }?.let { "$it 남음" }
    val notice = listOfNotNull(remaining, ui.runtime.actionableNotice, ui.runtime.restartNotice,
        ui.runtime.information).distinct().joinToString("\n\n")
    val suggestion = ui.runtime.suggestedLanguageCode
    // Regular timing updates remain in the details dialog. They aren't user alerts.
    val needsAttention = !ui.runtime.actionableNotice.isNullOrBlank() || !ui.runtime.restartNotice.isNullOrBlank() ||
        !ui.runtime.infoMessage.isNullOrBlank() || ui.runtime.skippedTranslations > 0 || ui.runtime.skippedSpeechSegments > 0
    val status = when {
        startPending -> "시작 준비 중"
        !running && messages.isNotEmpty() && ui.runtime.lastError == null -> "$captionAction 완료"
        else -> ui.runtime.phaseLabel
    }
    val foreground = MaterialTheme.colorScheme.onSurface.toArgb()
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val correctionColor = CorrectionHighlightPalette.colorInt(ui.settings.correctionHighlightColor,
        lightBackground = MaterialTheme.colorScheme.background.luminance() > 0.5f)

    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // Keep the background edge-to-edge; only content avoids bars/cutouts.
        // Inset padding consumes only what the ancestor has not already handled.
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val compactHeight = maxHeight < 300.dp
            val compact = isSplitCaptionCompact(maxWidth.value, maxHeight.value)
            val showPicker = showSplitPickerBar(maxWidth.value, maxHeight.value, LocalDensity.current.fontScale)
            val showStatus = reviewOnly || maxWidth >= (if (busy) 204.dp else 156.dp)
            val showLatest = !following && messages.isNotEmpty() && (reviewOnly || maxHeight >= 160.dp)
            Column(Modifier.fillMaxSize()) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RectangleShape) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .padding(start = if (compact) 8.dp else 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (reviewOnly) IconButton(onClick = onSettings, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "홈으로")
                    }
                    // On a very narrow split, status details are still reachable from More.
                    if (showStatus) {
                        Column(Modifier.weight(1f).heightIn(min = 48.dp)
                            .clickable(onClickLabel = "상태와 알림 보기", role = Role.Button) { showDetails = true }
                            .padding(vertical = 8.dp)) {
                            if (!compact && !reviewOnly) Text(when {
                                suggestion != null -> "언어 전환 추천 · 자세히"
                                needsAttention -> "알림 · 자세히 보기"
                                remaining != null -> "이용 시간 $remaining"
                                currentEngine == CaptionProcessingEngine.OPENAI -> "OpenAI · 분할 자막"
                                else -> "분할 자막"
                            }, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (!reviewOnly && !compact && running && !needsAttention &&
                                    (ui.runtime.phase == CaptionPhase.WAITING || ui.runtime.phase == CaptionPhase.PROCESSING)) {
                                    val dark = MaterialTheme.colorScheme.surfaceContainer.luminance() < 0.5f
                                    Box(Modifier.padding(end = 6.dp).size(8.dp)
                                        .background(if (dark) Color(0xFF43CA71) else Color(0xFF14763A), CircleShape))
                                }
                                Text(when {
                                    reviewOnly -> "마지막 자막"
                                    compact && (suggestion != null || needsAttention) -> "알림 · $status"
                                    compact && remaining != null && !ui.runtime.paused -> remaining
                                    else -> status
                                },
                                    style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (!reviewOnly) IconButton(onClick = if (busy) onPauseResume else if (ui.canStart) onStart else onSettings,
                        enabled = !stopping && !startPending, modifier = Modifier.size(48.dp)) {
                        val paused = ui.runtime.paused || !busy
                        Icon(if (paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                            contentDescription = if (!busy) { if (ui.canStart) startAction else "시작 준비" }
                            else if (paused) "$captionAction 계속" else "$captionAction 일시정지")
                    }
                    if (busy && !reviewOnly) IconButton(onClick = onStop, enabled = !stopping, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.Stop, contentDescription = if (startPending) "시작 취소" else "$captionAction 종료")
                    }
                    if (!reviewOnly) IconButton(onClick = { showMore = true }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "자막 설정 및 더 보기")
                    }
                }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                if (!reviewOnly) presentation.timeWarning?.let {
                    Text(it, style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite })
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (messages.isEmpty()) {
                        Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                .padding(horizontal = if (compact) 12.dp else 24.dp,
                                    vertical = if (compactHeight) 8.dp else 24.dp),
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(if (reviewOnly) "남아 있는 자막이 없습니다"
                                else if (busy) "자막 대기 중" else "영상 옆에, 자막만",
                                style = if (compact) MaterialTheme.typography.titleMedium
                                    else MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold)
                            if (!reviewOnly) Text(if (busy) "음성이 인식되면 자막이 여기에 표시됩니다."
                                else if (compact) "시작 후 함께 볼 앱을 선택하세요."
                                else "자막을 시작하고 함께 볼 앱을 선택하세요. 두 앱 사이의 경계선을 끌어 크기를 조절할 수 있어요.",
                                modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (!busy && !reviewOnly) Button(onClick = if (ui.canStart) onStart else onSettings,
                                modifier = Modifier.heightIn(min = 48.dp), shape = RectangleShape) {
                                Text(if (ui.canStart) startAction else "시작 준비")
                            }
                            if (!showPicker && !reviewOnly) {
                                TextButton(onClick = onChooseApp, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text("함께 볼 앱 선택", Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                                }
                            }
                        }
                    } else {
                        AndroidView(
                            factory = { context -> CaptionReadingView(context, reader).also { readingView = it } },
                            modifier = Modifier.fillMaxSize(),
                            update = { view ->
                                view.onFollowingChanged = { following = it }
                                view.render(messages, pairedOriginal && displaySettings.showOriginal && !focusCaption,
                                    displaySettings.textSizeSp, foreground, secondary, correctionColor,
                                    focusReading = focusCaption, recent = displaySettings.captionDisplayMode == CaptionDisplayMode.CAPTIONS)
                            }
                        )
                    }
                }
                if (showLatest) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RectangleShape) {
                        TextButton(onClick = { readingView?.showLatest() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(if (compact) "최신 자막으로 이동"
                                else "이전 자막 읽는 중 · 최신 자막으로 이동")
                        }
                    }
                }
                if (showPicker && !reviewOnly) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RectangleShape) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onChooseApp, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                            Icon(Icons.Outlined.Apps, contentDescription = null, modifier = Modifier.size(20.dp))
                            Text("함께 볼 앱 선택", Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = onSplitHelp, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.HelpOutline, contentDescription = "분할 화면 안내")
                        }
                    }
                    }
                }
            }
        }
    }
    if (showMore && !reviewOnly) AlertDialog(
        onDismissRequest = { showMore = false },
        shape = RectangleShape,
        title = { Text("자막 보기") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Text("분할 화면", style = MaterialTheme.typography.labelLarge)
                if (remaining != null) Text("이용 시간 $remaining")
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
                CaptionReadOption("최근 자막", if (ui.settings.readingFocusMode) "집중 모드: 최신 1개 구간" else "최근 2개 구간", ui.settings.captionDisplayMode == CaptionDisplayMode.CAPTIONS) {
                    onDisplayModeChange(CaptionDisplayMode.CAPTIONS)
                }
                CaptionReadOption("자막 목록", "최대 40개 구간", ui.settings.captionDisplayMode == CaptionDisplayMode.CHAT) {
                    onDisplayModeChange(CaptionDisplayMode.CHAT)
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                if (pairedOriginal && !focusCaption) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value = ui.settings.showOriginal, role = Role.Switch,
                            onValueChange = onShowOriginalChange),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("원문 함께 보기", Modifier.weight(1f))
                    Switch(checked = ui.settings.showOriginal, onCheckedChange = null)
                }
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
        confirmButton = { TextButton(onClick = { showMore = false }) { Text("닫기") } }
    )
    if (showDetails) AlertDialog(
        onDismissRequest = { showDetails = false }, shape = RectangleShape, title = { Text(status) },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Text(notice.ifBlank {
                    val processing = "동의한 음성을 자막 서버를 거쳐 OpenAI에 전송합니다."
                    "$processing 함께 볼 앱을 선택해도 캡처 대상이 그 앱으로 제한되지는 않습니다."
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
        confirmButton = { TextButton(onClick = { showDetails = false }) { Text("닫기") } }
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
