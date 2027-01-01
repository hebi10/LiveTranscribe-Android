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
import com.charles.livecaptionn.settings.CaptionTask

internal val CaptionTask.optionLabel: String
    get() = when (this) {
        CaptionTask.TRANSCRIBE -> "원문 자막"
        CaptionTask.TRANSLATE -> "한국어 번역"
    }

internal fun onlineUnavailableMessage() = "번역 서버 주소가 설정되지 않았습니다. 앱 버전을 확인해 주세요."

@Composable
internal fun OpenAiStartConsent(
    source: AudioSource,
    task: CaptionTask,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
    metered: Boolean = com.charles.livecaptionn.monetization.TimeWallet.enabled,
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
                if (metered) {
                    Text("첫 자막을 보내기 전까지 차감을 보류합니다. 응답이 없으면 최대 12초 후 중지하고 차감하지 않습니다. 첫 자막을 보내면 대기 중 처리한 음성도 포함해 차감합니다. 최소화 중에도 차감되며 일시정지 중에는 차감하지 않습니다.")
                }
                Text("연결을 관리하기 위해 앱 번역 서버에 임시 설치 식별자를 보냅니다.")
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
