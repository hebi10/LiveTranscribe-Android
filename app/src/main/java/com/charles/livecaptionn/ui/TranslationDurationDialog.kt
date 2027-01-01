package com.charles.livecaptionn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.charles.livecaptionn.settings.TranslationDuration

@Composable
internal fun TranslationDurationDialog(
    selected: TranslationDuration,
    choose: (TranslationDuration) -> Unit,
    dismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("자동 종료") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "영상과 만화 번역에 함께 적용됩니다. 시작한 뒤 일시정지한 시간도 포함해 설정한 시간이 지나면 자동으로 종료됩니다.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                if (com.charles.livecaptionn.monetization.TimeWallet.enabled) {
                    Text("충전한 시간과 별개입니다. 먼저 종료해도 쓰지 않은 잔액은 남습니다.",
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 12.dp))
                }
                Column(Modifier.selectableGroup()) {
                    for (duration in TranslationDuration.entries) {
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(duration == selected, role = Role.RadioButton) { choose(duration) }
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = duration == selected, onClick = null)
                            Text(duration.label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("취소") } },
    )
}
