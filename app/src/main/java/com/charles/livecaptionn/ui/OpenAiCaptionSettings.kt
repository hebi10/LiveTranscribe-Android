package com.charles.livecaptionn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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

internal const val CLOUD_RELAY_UNAVAILABLE =
    "지금은 온라인 자막을 이용할 수 없습니다. 오프라인을 선택하거나 예문을 미리 보세요."
internal const val CLOUD_RELAY_PROCESSING =
    "시작할 때마다 동의를 받은 뒤 선택한 음성을 OpenAI로 전송합니다."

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
            if (ui.cloudRelayAvailable) CLOUD_RELAY_PROCESSING
            else CLOUD_RELAY_UNAVAILABLE,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun RemoveOpenAiApiKeyDialog(onRemove: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("기존 API 키를 이 기기에서 삭제할까요?") },
        text = { Text("이 기기에 저장된 키만 삭제합니다. OpenAI 계정에서 발급한 키는 그대로 유지됩니다.") },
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
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("$audio 전송 동의") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("$result 위해 $audio 데이터를 온라인 자막 서비스를 거쳐 OpenAI에 실시간으로 전송합니다.")
                if (source == AudioSource.SYSTEM) {
                    Text("화면 영상은 보내지 않습니다. 동시에 재생되는 다른 앱의 소리도 캡처가 허용된 경우 함께 전송될 수 있습니다.")
                }
                Text("부정 사용을 막기 위해 Google Play Integrity로 앱을 확인하고 임시 설치 식별자를 전송합니다.")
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
