package com.charles.livecaptionn.account

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal fun durationLabel(seconds: Long): String = when {
    seconds < 60 -> "${seconds}초"
    seconds % 60 == 0L -> "${seconds / 60}분"
    else -> "${seconds / 60}분 ${seconds % 60}초"
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

private enum class PanelDialog { ACCOUNT, CHECKOUT, DELETE }

@Composable
fun AccountPanel(controller: AccountController, sessionBusy: Boolean, modifier: Modifier = Modifier) {
    val state by controller.state.collectAsStateWithLifecycle()
    val activity = LocalContext.current.activity()
    val enabled = !sessionBusy && !state.busy && !state.checkoutOpen
    var dialog by remember(state.signedIn, state.email, sessionBusy) { mutableStateOf<PanelDialog?>(null) }
    if (sessionBusy) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when {
            !state.configured -> Text("온라인 번역을 준비 중입니다. 지금은 자막 미리 보기를 이용해 주세요.",
                style = MaterialTheme.typography.bodyMedium)
            !state.signedIn -> {
                Text(if (state.walletConfigured) "로그인하면 충전한 시간을 다른 기기에서도 쓸 수 있습니다."
                    else "Google 로그인을 이용할 수 있습니다. 시간 충전과 온라인 번역은 준비 중입니다.",
                    style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { activity?.let(controller::signIn) },
                    enabled = enabled && activity != null,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (state.busy) "로그인 중" else "Google로 계속하기")
                }
            }
            !state.walletConfigured -> {
                Text(state.email ?: "Google 로그인 완료", style = MaterialTheme.typography.titleMedium)
                Text("시간 충전과 온라인 번역은 준비 중입니다.", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = controller::signOut, enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp)) { Text("로그아웃") }
            }
            else -> {
                val balance = state.remainingSeconds?.let { "남은 시간  ${durationLabel(it)}" }
                Text(balance ?: if (state.busy) "시간 확인 중" else "남은 시간 확인 필요",
                    style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!state.deletionRequested) {
                        if (state.prices.isEmpty()) {
                            OutlinedButton(onClick = controller::checkPurchases, enabled = !state.busy,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                                Text(when {
                                    state.busy -> "조회 중"
                                    state.checkoutOpen -> "결제 결과 확인"
                                    else -> "다시 조회"
                                })
                            }
                        } else {
                            OutlinedButton(onClick = { dialog = PanelDialog.CHECKOUT },
                                enabled = state.canCheckout && activity != null,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                                Text("시간 충전")
                            }
                        }
                    }
                    TextButton(onClick = { dialog = PanelDialog.ACCOUNT }, enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("내 계정") }
                }
            }
        }
        state.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    }

    if (!state.walletConfigured || !state.signedIn) return
    val close = { dialog = null }
    when (dialog) {
        PanelDialog.CHECKOUT -> CheckoutDialog(state, close) { minutes ->
            close()
            if (state.canCheckout && activity != null) controller.checkout(activity, minutes)
        }
        PanelDialog.ACCOUNT -> AlertDialog(
            onDismissRequest = close, title = { Text("내 계정") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.email?.let { Text(it) }
                    Text("최근 이용 내역", style = MaterialTheme.typography.titleSmall)
                    val formatter = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.KOREA) }
                    if (state.history.isEmpty()) Text(if (state.remainingSeconds == null)
                        "이용 내역을 불러오지 못했습니다." else "이용 내역이 없습니다.")
                    for (entry in state.history) {
                        val kind = when (entry.kind) {
                            "credit" -> "충전"
                            "debit" -> "이용"
                            "refund" -> "환불"
                            else -> "조정"
                        }
                        Text("${formatter.format(Date(entry.atMs))}  $kind ${durationLabel(kotlin.math.abs(entry.seconds))}")
                    }
                    if (!state.deletionRequested) TextButton(onClick = { dialog = PanelDialog.DELETE },
                        enabled = enabled) { Text("회원 탈퇴 요청", color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = close) { Text("닫기") } },
            dismissButton = { TextButton(onClick = { close(); controller.signOut() }, enabled = enabled) { Text("로그아웃") } }
        )
        PanelDialog.DELETE -> AlertDialog(
            onDismissRequest = close, title = { Text("회원 탈퇴를 요청할까요?") },
            text = {
                Text("요청을 접수하면 충전과 번역이 중단됩니다. 계정과 잔여 시간은 확인 후 삭제되며, " +
                    "결제 검증과 환불에 필요한 거래 기록은 보관될 수 있습니다. " +
                    "기기의 기록은 남습니다. 광고 제거 구독은 Google Play에서 별도로 해지해 주세요.",
                    modifier = Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = { TextButton(onClick = { close(); controller.requestDeletion() }, enabled = enabled) {
                Text("탈퇴 요청", color = MaterialTheme.colorScheme.error)
            } },
            dismissButton = { TextButton(onClick = close) { Text("취소") } }
        )
        null -> Unit
    }
}

@Composable
private fun CheckoutDialog(state: AccountState, close: () -> Unit, submit: (Int) -> Unit) {
    var minutes by rememberSaveable { mutableIntStateOf(30) }
    val price = state.prices[minutes]
    AlertDialog(
        onDismissRequest = close,
        title = { Text("시간 충전") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                state.email?.let { Text(it) }
                Text("30분부터 10분마다 500원씩 추가됩니다. 한 번에 최대 180분까지 충전할 수 있습니다.")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { minutes -= 10 }, enabled = minutes > 30) {
                        Icon(Icons.Outlined.Remove, "10분 빼기")
                    }
                    Text("${minutes}분", style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    IconButton(onClick = { minutes += 10 }, enabled = minutes < 180) {
                        Icon(Icons.Outlined.Add, "10분 더하기")
                    }
                }
                Row(Modifier.fillMaxWidth()) {
                    listOf(30, 60, 120).forEach { value ->
                        TextButton(onClick = { minutes = value }, modifier = Modifier.weight(1f)) {
                            Text("${value}분")
                        }
                    }
                }
                state.remainingSeconds?.let { Text("충전 후  ${durationLabel(it + minutes * 60)}") }
                if (price == null) Text("이 시간의 가격을 확인하지 못했습니다. 다른 시간을 선택해 주세요.")
                Text("내부 테스트 전용입니다. 테스트 카드가 보일 때만 진행하세요. 일반 결제수단은 실제로 청구될 수 있습니다.")
                Text("원문과 번역은 같은 요금입니다. 음성 처리 시간만 차감하며 환불 시 해당 주문의 미사용 시간을 회수합니다.")
            }
        },
        confirmButton = {
            Button(onClick = { submit(minutes) }, enabled = price != null && state.canCheckout) {
                Text(price?.let { "$it 결제" } ?: "가격 확인 필요")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("취소") } }
    )
}
