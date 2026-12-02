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
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.charles.livecaptionn.cloud.OPENAI_KEY_FORMAT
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
    canRemoveKey: Boolean,
    onTask: (CaptionTask) -> Unit,
    onEngine: (CaptionProcessingEngine) -> Unit,
    onEditKey: () -> Unit,
    onRemoveKey: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("자막 작업", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (task in listOf(CaptionTask.TRANSCRIBE, CaptionTask.TRANSLATE)) {
                CaptionOption(task.optionLabel, ui.settings.task == task, canChange) { onTask(task) }
            }
        }
        Text("처리 엔진", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (engine in CaptionProcessingEngine.entries) {
                CaptionOption(engine.optionLabel, ui.settings.processingEngine == engine, canChange) {
                    onEngine(engine)
                }
            }
        }
        if (ui.usesOpenAi) Text(
            "동의한 음성을 OpenAI에 직접 보내 자막을 생성합니다. 등록한 키의 프로젝트에 API 사용료가 청구됩니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (ui.hasOpenAiApiKey) {
            Text("키 등록됨", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = onEditKey, enabled = canChange,
                    shape = RectangleShape, modifier = Modifier.heightIn(min = 48.dp)) { Text("API 키 변경") }
                OutlinedButton(onClick = onRemoveKey, enabled = canRemoveKey,
                    shape = RectangleShape, modifier = Modifier.heightIn(min = 48.dp)) { Text("API 키 삭제") }
            }
        }
        if (ui.openAiKeyBusy || ui.openAiKeyError != null) {
            if (ui.openAiKeyBusy) Text("기기의 API 키 설정을 변경하고 있습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            ui.openAiKeyError?.let { AppStatusMessage(message = it, isError = true) }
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
internal fun OpenAiApiKeyDialog(hasRegisteredKey: Boolean, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var enteredKey by remember { mutableStateOf("") }
    var invalidFormat by remember { mutableStateOf(false) }
    val dismiss = {
        enteredKey = ""
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = dismiss,
        shape = RectangleShape,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (hasRegisteredKey) "OpenAI API 키 변경" else "OpenAI API 키 등록") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("본인의 OpenAI API 프로젝트에서 발급한 키를 입력하세요. 키는 이 기기에 암호화해 저장합니다. 유효 여부는 자막을 시작할 때 확인합니다.")
                OutlinedTextField(value = enteredKey, onValueChange = {
                    enteredKey = it
                    invalidFormat = false
                },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("OpenAI API 키") },
                    isError = invalidFormat,
                    supportingText = if (invalidFormat) {
                        { Text("OpenAI API 프로젝트에서 발급한 키 형식을 확인해 주세요.") }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation())
            }
        },
        confirmButton = {
            Button(onClick = {
                val key = enteredKey.trim()
                if (OPENAI_KEY_FORMAT.matches(key)) {
                    enteredKey = ""
                    onSave(key)
                } else {
                    invalidFormat = true
                }
            }, shape = RectangleShape,
                enabled = enteredKey.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) {
                Text("저장")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("취소") } }
    )
}

@Composable
internal fun RemoveOpenAiApiKeyDialog(onRemove: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RectangleShape,
        title = { Text("API 키를 기기에서 삭제할까요?") },
        text = { Text("진행 중인 OpenAI 자막을 종료합니다. OpenAI 계정의 키 폐기는 OpenAI 계정에서 할 수 있습니다.") },
        confirmButton = { TextButton(onClick = onRemove) { Text("키 삭제") } },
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
                Text("$result 위해 $audio 데이터를 OpenAI에 직접 실시간으로 전송합니다.")
                if (source == AudioSource.SYSTEM) {
                    Text("같은 기기에서 동시에 재생되는 다른 앱의 소리도 캡처가 허용된 경우 함께 전송될 수 있습니다.")
                }
                Text("API 사용료는 등록한 키가 속한 OpenAI 프로젝트에 청구됩니다.")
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
