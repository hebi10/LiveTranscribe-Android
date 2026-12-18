package com.charles.livecaptionn.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.charles.livecaptionn.cloud.LegacyItem
import com.charles.livecaptionn.cloud.LegacyKind
import com.charles.livecaptionn.cloud.LegacyStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LegacyKind.title: String get() = when (this) {
    LegacyKind.MODELS -> "이전 AI 모델과 다운로드 파일"
    LegacyKind.CREDENTIALS -> "이전 개인 API 키와 설치 식별자"
}

@Composable
internal fun LegacyStorageSettings(enabled: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = remember(context) { LegacyStorage(context.applicationContext.noBackupFilesDir) }
    var items by remember(storage) { mutableStateOf(emptyList<LegacyItem>()) }
    var pending by remember(storage) { mutableStateOf<LegacyItem?>(null) }
    var busy by remember(storage) { mutableStateOf(true) }
    var message by remember(storage) { mutableStateOf<String?>(null) }

    suspend fun reload() {
        items = withContext(Dispatchers.IO) { storage.scan() }
        busy = false
    }
    LaunchedEffect(storage) { reload() }
    LaunchedEffect(enabled) { if (!enabled) pending = null }
    if (items.isEmpty() && message == null) return

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("이전 버전 데이터 정리", style = MaterialTheme.typography.titleMedium)
        items.forEach { item ->
            Text(item.kind.title)
            if (item.failed) {
                Text("파일 상태를 확인할 수 없어 삭제를 차단했습니다. 다시 조회해 주세요.")
            } else {
                val size = Formatter.formatFileSize(context, item.bytes)
                OutlinedButton(
                    onClick = { pending = item },
                    enabled = enabled && !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RectangleShape
                ) { Text("삭제 검토 · $size") }
            }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (items.isNotEmpty()) {
            TextButton(
                enabled = enabled && !busy,
                onClick = {
                    busy = true
                    message = null
                    scope.launch { reload() }
                }
            ) { Text(if (busy) "확인 중…" else "다시 조회") }
        }
    }

    val selected = pending ?: return
    if (!enabled || busy) return
    AlertDialog(
        shape = RectangleShape,
        onDismissRequest = { pending = null },
        title = { Text("이 기기에서 삭제할까요?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${selected.kind.title} · ${Formatter.formatFileSize(context, selected.bytes)}")
                Text("삭제하면 복구할 수 없습니다. 번역 기록, 용어집, 설정과 충전 시간은 유지됩니다.")
                if (selected.kind == LegacyKind.CREDENTIALS) {
                    Text("기기에 저장된 정보만 삭제합니다. OpenAI에서 발급한 키는 계속 유효합니다.")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (busy || !enabled) return@TextButton
                busy = true
                pending = null
                scope.launch {
                    val removed = withContext(Dispatchers.IO) { storage.removeConfirmed(selected) }
                    message = if (removed) "선택한 항목을 삭제했습니다."
                    else "정리를 완료하지 못했습니다. 남은 항목을 다시 확인해 주세요."
                    reload()
                }
            }) { Text("삭제", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { pending = null }) { Text("취소") } }
    )
}
