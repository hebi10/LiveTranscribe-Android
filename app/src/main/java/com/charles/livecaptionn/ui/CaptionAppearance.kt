package com.charles.livecaptionn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.charles.livecaptionn.settings.AppThemeMode
import com.charles.livecaptionn.settings.BubbleCaptionOptions
import com.charles.livecaptionn.settings.CaptionDisplayMode
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.settings.CorrectionHighlightPalette

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CaptionAppearance(ui: MainUiState, viewModel: MainViewModel) {
    val offlineTranslation = ui.settings.task == CaptionTask.TRANSLATE && !ui.usesOpenAi
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("화면 테마", style = MaterialTheme.typography.titleMedium)
        HomeChoices(
            listOf(AppThemeMode.SYSTEM to "시스템", AppThemeMode.LIGHT to "라이트",
                AppThemeMode.DARK to "다크"),
            ui.settings.appThemeMode, true, viewModel::updateAppThemeMode
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("자막 표시", style = MaterialTheme.typography.titleMedium)
        SettingToggle("시청 집중 모드", ui.settings.readingFocusMode,
            viewModel::updateReadingFocusMode)
        Text(if (offlineTranslation) "최근 자막에서 가장 새 문장에 집중합니다. 원문과 2차 교정은 잠시 꺼지며 기존 설정은 유지됩니다."
            else "최근 자막에서 가장 새 문장에 집중합니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        HomeChoices(
            listOf(CaptionDisplayMode.CAPTIONS to "최근 자막", CaptionDisplayMode.CHAT to "자막 목록"),
            ui.settings.captionDisplayMode, true, viewModel::updateCaptionDisplayMode
        )
        Text(if (ui.settings.captionDisplayMode == CaptionDisplayMode.CHAT)
            "최근 40개 자막 구간을 모아 봅니다. 읽는 동안 자동 이동이 멈춥니다."
            else if (ui.settings.readingFocusMode) "최신 구간 1개를 표시합니다. 이전 자막은 목록에서 읽을 수 있습니다."
             else "최근 2개 자막 구간을 표시합니다. 창 너비에 따라 줄바꿈됩니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("확정된 문장부터 자막을 표시합니다. 인식이 지연되면 일부 음성 구간이 생략될 수 있습니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (ui.settings.captionPlacement != CaptionPlacement.BUBBLE) {
            val placement = ui.settings.captionPlacement
            CaptionScene(placement, ui.settings.previewText(placement), imageHeight = 144.dp)
        }
        Text("글자 크기  " + ui.settings.textSizeSp.toInt() + "sp")
        Slider(value = ui.settings.textSizeSp, onValueChange = viewModel::updateTextSize,
            valueRange = 14f..40f)
        if (offlineTranslation) {
            SettingToggle("원문도 함께 표시", ui.settings.showOriginal,
                viewModel::updateShowOriginal)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text("2차 AI 자막 교정", style = MaterialTheme.typography.titleMedium)
            SettingToggle("확정 자막을 한 번 더 다듬기", ui.settings.aiCorrectionEnabled,
                viewModel::updateAiCorrectionEnabled)
            Text("1차 번역은 바로 표시합니다. 시청 집중 모드 또는 번역 대기 중에는 2차 교정을 생략합니다. 별도 AI 모델을 다운로드하지 않습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            SettingToggle("교정된 단어 색상 강조", ui.settings.correctionHighlightEnabled,
                viewModel::updateCorrectionHighlightEnabled)
            Text("강조 색상", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val light = MaterialTheme.colorScheme.background.luminance() > 0.5f
                for (swatch in CorrectionHighlightPalette.SWATCHES) {
                    val selected = ui.settings.correctionHighlightColor == swatch.id
                    val tint = Color(CorrectionHighlightPalette.colorInt(swatch.id, light))
                    if (selected) FilledTonalButton(
                        shape = MaterialTheme.shapes.medium,
                        onClick = { viewModel.updateCorrectionHighlightColor(swatch.id) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { this.selected = true }
                    ) { Text(swatch.label, color = tint) }
                    else OutlinedButton(
                        shape = MaterialTheme.shapes.medium,
                        onClick = { viewModel.updateCorrectionHighlightColor(swatch.id) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { this.selected = false }
                    ) { Text(swatch.label, color = tint) }
                }
            }
            Text("강조 시간", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (duration in CorrectionHighlightPalette.DURATIONS_MS) {
                    val selected = ui.settings.correctionHighlightDurationMs == duration
                    val label = when (duration) {
                        1000 -> "1초"
                        1500 -> "1.5초"
                        else -> "2초"
                    }
                    if (selected) FilledTonalButton(
                        shape = MaterialTheme.shapes.medium,
                        onClick = { viewModel.updateCorrectionHighlightDuration(duration) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { this.selected = true }
                    ) { Text(label) }
                    else OutlinedButton(
                        shape = MaterialTheme.shapes.medium,
                        onClick = { viewModel.updateCorrectionHighlightDuration(duration) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { this.selected = false }
                    ) { Text(label) }
                }
            }
            Text("기본값: 초록 · 1초. 강조가 끝나면 현재 자막 색상으로 복원합니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (ui.settings.task == CaptionTask.TRANSLATE) {
            Text("OpenAI 번역은 한국어 자막만 표시합니다. 원문과 교정 설정은 오프라인 번역에 적용됩니다.",
                style = MaterialTheme.typography.bodyMedium)
        }
        if (ui.settings.captionPlacement == CaptionPlacement.BUBBLE) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text("버블 자막", style = MaterialTheme.typography.titleMedium)
            Text("화면 가장자리의 원형 버튼을 누르면 같은 설정을 영상 위에서도 변경할 수 있습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            CaptionScene(CaptionPlacement.BUBBLE, ui.settings.previewText(CaptionPlacement.BUBBLE), 144.dp)
            Text("자막 유지 시간", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (duration in BubbleCaptionOptions.durationsMs) {
                    val selected = ui.settings.bubbleHoldMs == duration
                    if (selected) FilledTonalButton(
                        shape = MaterialTheme.shapes.medium,
                        onClick = { viewModel.updateBubbleHoldMs(duration) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { this.selected = true }
                    ) { Text((duration / 1000).toString() + "초") }
                    else OutlinedButton(
                        shape = MaterialTheme.shapes.medium,
                        onClick = { viewModel.updateBubbleHoldMs(duration) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { this.selected = false }
                    ) { Text((duration / 1000).toString() + "초") }
                }
            }
            Text("버블 글자 크기", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (size in BubbleCaptionOptions.textSizesSp) {
                    val selected = ui.settings.bubbleTextSizeSp == size
                    if (selected) FilledTonalButton(
                        shape = MaterialTheme.shapes.medium,
                        onClick = { viewModel.updateBubbleTextSizeSp(size) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { this.selected = true }
                    ) { Text(size.toInt().toString() + "sp") }
                    else OutlinedButton(
                        shape = MaterialTheme.shapes.medium,
                        onClick = { viewModel.updateBubbleTextSizeSp(size) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { this.selected = false }
                    ) { Text(size.toInt().toString() + "sp") }
                }
            }
            if (offlineTranslation) {
                SettingToggle("원문 함께 표시", ui.settings.bubbleShowOriginal,
                    viewModel::updateBubbleShowOriginal)
            }
            OutlinedButton(
                shape = MaterialTheme.shapes.medium,
                onClick = viewModel::resetBubblePosition,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text("버블 위치 초기화") }
        }
        if (ui.settings.captionPlacement == CaptionPlacement.POPUP) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text("팝업 자막창", style = MaterialTheme.typography.titleMedium)
            Text("팝업의 투명도를 조절하거나 저장된 위치와 크기를 초기화합니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("팝업 불투명도: " + (ui.settings.overlayOpacity * 100).toInt() + "%")
            Slider(value = ui.settings.overlayOpacity, onValueChange = viewModel::updateOpacity,
                valueRange = 0.2f..1f)
            OutlinedButton(
                shape = MaterialTheme.shapes.medium,
                onClick = viewModel::resetOverlayPosition,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text("팝업 위치·크기 초기화") }
        }
    }
}

@Composable
internal fun SettingToggle(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = null)
    }
}
