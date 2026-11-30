package com.charles.livecaptionn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionTask

internal val CaptionTask.optionLabel: String
    get() = when (this) {
        CaptionTask.TRANSCRIBE -> "음성 인식만"
        CaptionTask.TRANSLATE -> "한국어 번역"
    }

internal val CaptionProcessingEngine.optionLabel: String
    get() = when (this) {
        CaptionProcessingEngine.OFFLINE -> "오프라인"
        CaptionProcessingEngine.OPENAI -> "OpenAI"
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CaptionProcessingSettings(
    ui: MainUiState,
    canChange: Boolean,
    onTask: (CaptionTask) -> Unit,
    onEngine: (CaptionProcessingEngine) -> Unit,
    onDisconnect: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("자막 작업", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (task in listOf(CaptionTask.TRANSCRIBE, CaptionTask.TRANSLATE)) {
                CaptionOption(task.optionLabel, ui.settings.task == task, canChange) { onTask(task) }
            }
        }
        if (ui.openAiConnection != OpenAiConnection.UNAVAILABLE || ui.usesOpenAi) {
            Text("처리 엔진", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (engine in CaptionProcessingEngine.entries) {
                    if (engine == CaptionProcessingEngine.OPENAI &&
                        ui.openAiConnection == OpenAiConnection.UNAVAILABLE) continue
                    CaptionOption(engine.optionLabel, ui.settings.processingEngine == engine, canChange) {
                        onEngine(engine)
                    }
                }
            }
            if (ui.usesOpenAi) Text(
                "선택한 음성을 연결 서버를 통해 OpenAI로 보내 자막을 생성합니다. API 사용료가 발생할 수 있습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (ui.openAiConnection == OpenAiConnection.PAIRED) {
                OutlinedButton(onClick = onDisconnect, enabled = !ui.openAiPairingBusy,
                    shape = RectangleShape, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("OpenAI 연결 해제")
                }
            }
            if (ui.openAiPairingBusy) Text("OpenAI 연결 상태를 변경하고 있습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            ui.openAiPairingError?.let { AppStatusMessage(message = it, isError = true) }
        }
    }
}

@Composable
private fun CaptionOption(label: String, isSelected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val modifier = Modifier.heightIn(min = 48.dp).semantics { selected = isSelected }
    if (isSelected) FilledTonalButton(onClick = onClick, enabled = enabled,
        shape = RectangleShape, modifier = modifier) { Text(label) }
    else OutlinedButton(onClick = onClick, enabled = enabled,
        shape = RectangleShape, modifier = modifier) { Text(label) }
}

@Composable
internal fun OpenAiConnectionDialog(onPair: (String) -> Unit, onDismiss: () -> Unit) {
    var enteredCode by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RectangleShape,
        title = { Text("OpenAI 연결") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("연결 서버 관리자가 발급한 일회용 코드를 입력하세요. OpenAI API 키는 서버에서 관리합니다.")
                OutlinedTextField(value = enteredCode, onValueChange = { enteredCode = it.take(64) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("일회용 연결 코드") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation())
            }
        },
        confirmButton = {
            Button(onClick = { onPair(enteredCode.trim()) }, shape = RectangleShape,
                enabled = enteredCode.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) {
                Text("연결")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } }
    )
}

@Composable
internal fun OpenAiStartConsent(
    source: AudioSource,
    task: CaptionTask,
    onAccept: () -> Unit,
    onDismiss: () -> Unit
) {
    val audio = if (source == AudioSource.SYSTEM) "동영상 음성" else "마이크 음성"
    val result = if (task == CaptionTask.TRANSCRIBE) "말한 언어 그대로 자막을 만들기" else "한국어 자막을 만들기"
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RectangleShape,
        title = { Text("OpenAI에 $audio 보내기") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("$result 위해 $audio 데이터를 앱의 연결 서버를 거쳐 OpenAI에 실시간으로 전송합니다.")
                Text("OpenAI API 사용료가 발생하며, 한 세션은 최대 30분입니다.")
                Text("앱은 온라인 음성과 자막을 기록으로 저장하지 않습니다. 일시정지하거나 중지하면 새 음성 전송을 멈춥니다.")
            }
        },
        confirmButton = {
            Button(onClick = onAccept, shape = RectangleShape,
                modifier = Modifier.heightIn(min = 48.dp)) { Text("동의하고 시작") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } }
    )
}
