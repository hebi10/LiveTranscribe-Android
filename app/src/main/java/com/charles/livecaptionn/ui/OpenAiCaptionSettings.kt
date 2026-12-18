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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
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
        CaptionProcessingEngine.OPENAI -> "온라인"
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CaptionProcessingSettings(
    ui: MainUiState,
    canChange: Boolean,
    onTask: (CaptionTask) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("자막 작업", style = MaterialTheme.typography.titleMedium)
        HomeChoices(
            listOf(CaptionTask.TRANSCRIBE, CaptionTask.TRANSLATE).map { it to it.optionLabel },
            ui.settings.task, canChange, onTask
        )
    }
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
        title = { Text("$audio 전송에 동의하시겠어요?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("$result 위해 선택한 음성을 자막 서버를 거쳐 OpenAI로 보냅니다. 영상 화면은 전송하지 않습니다.")
                if (source == AudioSource.SYSTEM) {
                    Text("같은 기기에서 동시에 재생되는 다른 앱의 소리도 캡처가 허용된 경우 함께 전송될 수 있습니다.")
                }
                Text("원문과 번역 모두 10분에 500원입니다. 처리한 음성 길이만큼 차감하며 짧은 침묵도 포함됩니다. 일시정지와 종료 시 전송을 멈춥니다.")
                Text("음성은 앱에 저장하지 않습니다. 기록 저장을 켠 경우에만 확정된 번역을 이 기기에 저장합니다.")
            }
        },
        confirmButton = {
            Button(onClick = onAccept, shape = RectangleShape,
                modifier = Modifier.heightIn(min = 48.dp)) { Text("동의하고 시작") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } }
    )
}
