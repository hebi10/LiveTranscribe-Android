package com.charles.livecaptionn.monetization

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.charles.livecaptionn.BuildConfig
import kotlinx.coroutines.launch

@Composable
internal fun WalletPanel(activity: Activity, sessionBusy: Boolean, onBack: () -> Unit, reconnect: () -> Unit) {
    val wallet by TimeWallet.state.collectAsStateWithLifecycle()
    val latestSessionBusy by rememberUpdatedState(sessionBusy)
    val scope = rememberCoroutineScope()
    val controlsEnabled = !sessionBusy && !wallet.busy
    val canDelete = controlsEnabled && !wallet.demo && !wallet.checkoutPending && wallet.accountId != null
    var showDemo by remember(wallet.signedIn, sessionBusy) { mutableStateOf(false) }
    var confirmDelete by remember(wallet.accountId) { mutableStateOf(false) }
    val button = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    LaunchedEffect(Unit) { TimeWallet.onResume() }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 704.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (sessionBusy) {
                Text("번역이 끝나면 계정을 변경하거나 시간권을 구매할 수 있습니다.")
            }
            if (wallet.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            wallet.message?.let { StatusText(it) }

            if (!wallet.signedIn) {
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("첫 로그인 시 무료 10분", style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold)
                        Text("Google 계정당 한 번 드립니다. 영상·마이크와 만화 화면 번역에 함께 사용할 수 있습니다.")
                        Text("이미지 번역은 하루 5장까지 이용할 수 있습니다.")
                    }
                }
                Text("로그인하면 같은 계정으로 다른 기기에서도 남은 번역 시간을 확인할 수 있습니다.")
                Button(onClick = { TimeWallet.signIn(activity) }, enabled = controlsEnabled && wallet.loginReady,
                    shape = MaterialTheme.shapes.medium, modifier = button) { Text("Google 계정으로 로그인") }
                OutlinedButton(onClick = { showDemo = true }, enabled = controlsEnabled && wallet.loginReady,
                    shape = MaterialTheme.shapes.medium, modifier = button) { Text("데모 계정 / Demo") }
                DetailText("로그인 전에도 설정과 저장된 번역 기록, 예문을 볼 수 있습니다.")
            } else {
                val label = if (wallet.demo) "데모 계정 / Demo" else TimeWallet.accountLabel()
                label?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("남은 번역 시간", style = MaterialTheme.typography.titleMedium)
                        Text(wallet.remainingTime, style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold)
                        Text("영상·마이크와 만화 화면 번역에 함께 사용합니다.")
                        HorizontalDivider()
                        Text("오늘 남은 이미지  ${wallet.remainingImages}",
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("저장한 이미지 기준으로 한국 시간 자정에 한도가 갱신됩니다.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }

                if (!wallet.demo) wallet.billingMessage?.let { StatusText(it) }
                OutlinedButton(onClick = { TimeWallet.refreshPurchases(reconnect) },
                    enabled = controlsEnabled, modifier = button,
                    shape = MaterialTheme.shapes.medium) {
                    Text(if (wallet.demo) "잔액 다시 확인" else "잔액과 구매 내역 다시 확인")
                }

                if (wallet.demo) {
                    DetailText("구매 없이 번역을 이용할 수 있습니다. No purchase is required.")
                } else if (BuildConfig.TIME_SALES_ENABLED && wallet.salesEnabled) {
                    Text("시간 충전", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    DetailText("분당 100원입니다. Google Play에서 한 번 결제하면 자동 갱신되지 않습니다.")
                    for (pack in TimePack.entries) {
                        val price = wallet.prices[pack] ?: "가격 확인 필요"
                        OutlinedButton(
                            onClick = { scope.launch { TimeWallet.purchase(activity, pack) { latestSessionBusy } } },
                            enabled = wallet.canBuy(pack, BuildConfig.TIME_SALES_ENABLED, sessionBusy),
                            shape = MaterialTheme.shapes.medium, modifier = button
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("${pack.label} · $price")
                                wallet.afterPurchase(pack)?.let {
                                    Text("충전 후 $it", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                } else if (wallet.seconds != null) {
                    DetailText("현재 새 시간권을 구매할 수 없습니다.")
                }

                HorizontalDivider()
                OutlinedButton(onClick = TimeWallet::signOut, enabled = controlsEnabled, modifier = button,
                    shape = MaterialTheme.shapes.medium) { Text("로그아웃") }
                if (!wallet.demo) {
                    TextButton(onClick = { confirmDelete = true }, enabled = canDelete, modifier = button) {
                        Text("계정 삭제")
                    }
                }
            }
            TextButton(onClick = onBack, modifier = button) { Text("닫기") }
        }
    }

    if (showDemo && !wallet.signedIn && !sessionBusy) {
        DemoSignInDialog(wallet) { showDemo = false }
    }
    if (confirmDelete && !wallet.demo) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("바로번역 계정을 삭제할까요?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("계정과 남은 번역 시간이 삭제됩니다. 삭제 후에는 복구할 수 없습니다.")
                    Text("무료 시간 중복 지급을 막기 위한 비식별 체험 참여 기록과 필요한 거래 내역은 별도로 보관합니다.")
                    Text("Google 계정과 기기에 저장된 기록 및 이미지는 유지됩니다. Google Play 구독은 자동으로 취소되지 않습니다.")
                    Text("계속하려면 현재 로그인한 Google 계정으로 다시 인증해 주세요.")
                }
            },
            confirmButton = {
                TextButton(enabled = canDelete, onClick = {
                    confirmDelete = false
                    TimeWallet.deleteAccount(activity)
                }) { Text("재인증 후 삭제", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("취소") } }
        )
    }
}

@Composable
private fun DetailText(message: String) {
    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun StatusText(message: String) {
    Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
}
