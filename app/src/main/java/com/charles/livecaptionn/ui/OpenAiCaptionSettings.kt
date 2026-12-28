package com.charles.livecaptionn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.charles.livecaptionn.cloud.validPersonalCredential
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionTask

internal val CaptionTask.optionLabel: String
    get() = when (this) {
        CaptionTask.TRANSCRIBE -> "원문 자막"
        CaptionTask.TRANSLATE -> "한국어 번역"
    }

internal val CaptionProcessingEngine.optionLabel: String
    get() = when (this) {
        CaptionProcessingEngine.OFFLINE -> "오프라인"
        CaptionProcessingEngine.OPENAI -> "온라인"
    }

internal fun onlineUnavailableMessage(personalKey: Boolean): String = if (personalKey) {
    "저장한 개인 API 키를 읽을 수 없습니다. 개인 API 키 설정에서 다시 입력해 주세요. (OA-13)"
} else {
    "온라인 연결을 준비하지 못했습니다. 개인 API 키를 설정하거나 오프라인을 선택해 주세요."
}

internal fun MainUiState.captionProcessingInfo(engine: CaptionProcessingEngine): String = when {
    engine == CaptionProcessingEngine.OFFLINE -> "음성 인식과 번역은 기기에서 처리됩니다."
    openAiKeyBusy -> "온라인 연결 설정을 저장하고 있습니다."
    !onlineAvailable -> onlineUnavailableMessage(usesPersonalKey)
    usesPersonalKey -> "개인 API 키로 OpenAI에 직접 연결합니다. 본인 계정에 사용료가 청구됩니다."
    hasOpenAiApiKey -> "공용 서비스는 Google Play 인증이 필요합니다. 저장된 개인 키를 사용하려면 개인 API 키 설정에서 선택하세요."
    else -> "공용 서비스는 Google Play 인증 후 앱 로그인이나 시간 충전 없이 이용할 수 있습니다. 음성을 보내기 전에 매번 동의를 받습니다."
}

@Composable
internal fun CaptionProcessingSettings(
    ui: MainUiState,
    canChange: Boolean,
    onEngine: (CaptionProcessingEngine) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("음성 처리", style = MaterialTheme.typography.titleMedium)
        HomeChoices(
            CaptionProcessingEngine.entries.map { it to it.optionLabel },
            ui.settings.processingEngine, canChange, onEngine
        )
        if (ui.usesOpenAi) Text(
            ui.captionProcessingInfo(ui.settings.processingEngine),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun OnlineConnectionSettings(
    ui: MainUiState,
    enabled: Boolean,
    configure: (Boolean, String?) -> Unit,
    remove: () -> Unit
) {
    var editing by remember { mutableStateOf(false) }
    Text("온라인 연결", style = MaterialTheme.typography.titleMedium)
    Text(when {
        ui.openAiKeyBusy -> "설정을 저장하고 있습니다."
        ui.usesPersonalKey && ui.hasOpenAiApiKey -> "개인 API 키 사용 중 · OpenAI 직접 연결"
        ui.usesPersonalKey -> "저장한 API 키를 읽을 수 없습니다. 키를 다시 입력해 주세요."
        ui.cloudRelayAvailable -> "앱 공용 서비스 사용 중 · Google Play 인증 필요"
        else -> "앱 공용 서비스를 사용할 수 없습니다."
    })
    Text("개인 키를 사용하면 Google Play 인증 없이 음성과 만화 대사를 OpenAI로 직접 보냅니다. " +
        "사용량에 따라 본인 OpenAI 계정에 요금이 청구됩니다.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val button = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    if (ui.usesPersonalKey && ui.cloudRelayAvailable) {
        OutlinedButton(onClick = { configure(false, null) }, enabled = enabled,
            modifier = button) { Text("앱 공용 서비스로 전환") }
    } else if (!ui.usesPersonalKey && ui.hasOpenAiApiKey) {
        Button(onClick = { configure(true, null) }, enabled = enabled, modifier = button) {
            Text("저장된 개인 키 사용")
        }
    }
    OutlinedButton(onClick = { editing = true }, enabled = enabled, modifier = button) {
        Text(if (ui.hasOpenAiApiKey) "개인 API 키 변경" else "개인 API 키 입력")
    }
    if (ui.hasOpenAiApiKey) TextButton(onClick = remove, enabled = enabled, modifier = button) {
        Text("기기에서 API 키 삭제")
    }
    ui.openAiKeyError?.let { AppStatusMessage(message = it, isError = true) }
    if (editing && enabled) PersonalKeyDialog(
        onSave = {
            editing = false
            configure(true, it)
        },
        onDismiss = { editing = false }
    )
}

@Composable
private fun PersonalKeyDialog(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    // Do not put a credential in saved instance state or the ViewModel's observable state.
    var input by remember { mutableStateOf("") }
    val valid = validPersonalCredential(input)
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("개인 OpenAI API 키") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("키를 이 기기에 암호화해 저장합니다. 온라인 번역에는 내 계정의 사용료가 발생합니다. " +
                    "키와 사용 권한은 번역을 시작할 때 확인합니다.")
                OutlinedTextField(value = input, onValueChange = { input = it.trim().take(516) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("API 키") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                if (input.isNotEmpty() && !valid) Text("키 전체를 입력해 주세요.",
                    color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { Button(onClick = { onSave(input) }, enabled = valid) { Text("저장하고 사용") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } }
    )
}

@Composable
internal fun RemoveOpenAiApiKeyDialog(onRemove: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("기존 API 키를 이 기기에서 삭제할까요?") },
        text = { Text("이 기기에서만 키를 삭제합니다. 이후 공용 서비스에는 Google Play 인증이 필요합니다. OpenAI 계정에서 발급한 키는 그대로 유지됩니다.") },
        confirmButton = { TextButton(onClick = onRemove) { Text("키 삭제") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } }
    )
}

@Composable
internal fun OpenAiStartConsent(
    source: AudioSource,
    task: CaptionTask,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
    personalKey: Boolean = false
) {
    val audio = if (source == AudioSource.SYSTEM) "동영상 음성" else "마이크 음성"
    val result = if (task == CaptionTask.TRANSCRIBE) "말한 언어 그대로 자막을 만들기" else "한국어 자막을 만들기"
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("$audio 전송 동의") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (personalKey) "$result 위해 $audio 데이터를 개인 API 키로 OpenAI에 직접 전송합니다."
                    else "$result 위해 $audio 데이터를 온라인 자막 서비스를 거쳐 OpenAI에 실시간으로 전송합니다.")
                if (source == AudioSource.SYSTEM) {
                    Text("화면 영상은 보내지 않습니다. 동시에 재생되는 다른 앱의 소리도 캡처가 허용된 경우 함께 전송될 수 있습니다.")
                }
                if (personalKey) Text("본인 OpenAI 계정에 사용료가 청구됩니다. 앱의 공용 서비스로 자동 전환하지 않습니다.")
                else Text("부정 사용을 막기 위해 Google Play Integrity로 앱을 확인하고 임시 설치 식별자를 전송합니다.")
                Text("앱은 온라인 음성과 자막을 기록으로 저장하지 않습니다. 일시정지하거나 중지하면 새 음성 전송을 멈춥니다.")
            }
        },
        confirmButton = {
            Button(onClick = onAccept,
                modifier = Modifier.heightIn(min = 48.dp)) { Text("동의하고 시작") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } }
    )
}
