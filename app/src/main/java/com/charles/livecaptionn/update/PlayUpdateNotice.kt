package com.charles.livecaptionn.update

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.charles.livecaptionn.BuildConfig
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.graphics.RectangleShape

@Composable
internal fun PlayUpdateNotice(canPresent: Boolean, canInterrupt: () -> Boolean, installNotice: Boolean) {
    val updates = LocalPlayUpdates.current ?: return
    val currentGuard by rememberUpdatedState(canInterrupt)
    val prompt = updates.prompt(canPresent) ?: return
    if ((prompt == UpdatePrompt.INSTALL) != installNotice) return

    val dismiss = { updates.dismiss(prompt) }
    val confirm = { updates.act(prompt) { currentGuard() } }
    if (installNotice) {
        UpdatePanel(prompt, updates.actionFailed, updates.busy, confirm, dismiss)
    } else {
        Dialog(onDismissRequest = dismiss) {
            UpdatePanel(prompt, updates.actionFailed, updates.busy, confirm, dismiss)
        }
    }
}

@Composable
private fun UpdatePanel(
    prompt: UpdatePrompt,
    failed: Boolean,
    busy: Boolean,
    confirm: () -> Unit,
    dismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val installation = prompt == UpdatePrompt.INSTALL
    val label = when (prompt) {
        UpdatePrompt.DOWNLOAD -> "업데이트"
        UpdatePrompt.STORE -> "Google Play에서 열기"
        UpdatePrompt.INSTALL -> "재시작 후 설치"
    }
    Surface(
        modifier = Modifier.padding(if (installation) 12.dp else 0.dp).widthIn(max = 336.dp).fillMaxWidth()
            .testTag(if (installation) "play-update-install" else "play-update-offer"),
        shape = RectangleShape,
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outline),
    ) {
        BoxWithConstraints(Modifier.padding(if (installation) 12.dp else 20.dp)) {
            val stacked = maxWidth < 245.dp || LocalDensity.current.fontScale > 1.25f || prompt == UpdatePrompt.STORE
            val panelContent = if (installation) Modifier else Modifier.verticalScroll(rememberScrollState())
            Column(panelContent, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (installation) "업데이트 준비 완료" else "업데이트가 있어요",
                    modifier = Modifier.semantics { heading() },
                    color = colors.onSurface,
                    style = if (installation) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge,
                )
                if (!installation) {
                    Text("Google Play에서 새 버전을 받을 수 있어요.", color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium)
                }
                if (failed) {
                    Text(
                        if (installation) "설치하지 못했어요. 다시 시도해 주세요."
                        else "업데이트를 시작하지 못했어요. 다시 시도해 주세요.",
                        color = colors.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (stacked) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        UpdateButton("나중에", dismiss, Modifier.fillMaxWidth(), filled = false)
                        UpdateButton(label, confirm, Modifier.fillMaxWidth(), filled = true, enabled = !busy)
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        UpdateButton("나중에", dismiss, Modifier.weight(1f), filled = false)
                        UpdateButton(label, confirm, Modifier.weight(1f), filled = true, enabled = !busy)
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateButton(
    label: String,
    action: () -> Unit,
    modifier: Modifier,
    filled: Boolean,
    enabled: Boolean = true,
) {
    val target = modifier.heightIn(min = 48.dp)
    if (filled) {
        Button(onClick = action, modifier = target, enabled = enabled, shape = RectangleShape) {
            Text(label)
        }
    } else {
        OutlinedButton(onClick = action, modifier = target, enabled = enabled,
            shape = RectangleShape, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
            Text(label)
        }
    }
}

@Composable
internal fun AppVersionSettings(available: Boolean) {
    val updates = LocalPlayUpdates.current
    Text("앱 정보", style = MaterialTheme.typography.titleMedium)
    Text("버전 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    if (updates == null) return
    DisposableEffect(updates, available) {
        onDispose { updates.clearManualCheck() }
    }
    val result = updates.manual
    OutlinedButton(
        onClick = updates::checkFromSettings,
        enabled = available && !updates.busy && result != ManualCheck.CHECKING,
        shape = RectangleShape, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    ) { Text("업데이트 확인") }
    if (!available) {
        Text("자막과 모델 준비가 끝난 뒤 확인할 수 있습니다.")
    } else if (result != ManualCheck.IDLE) {
        Text(result.label, style = MaterialTheme.typography.bodyMedium)
        if (result == ManualCheck.AVAILABLE && !updates.isPreview) {
            Button(onClick = updates::openManualListing, enabled = !updates.busy,
                shape = RectangleShape, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Google Play에서 열기")
            }
        }
    }
}
