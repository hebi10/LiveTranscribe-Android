package com.charles.livecaptionn.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import com.charles.livecaptionn.monetization.TimeWallet
import com.charles.livecaptionn.monetization.WalletPanel
import androidx.compose.material.icons.outlined.Timer
import com.charles.livecaptionn.comic.ComicSession
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Surface
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.charles.livecaptionn.update.AppVersionSettings
import com.charles.livecaptionn.update.LocalPlayUpdates
import androidx.compose.foundation.text.selection.SelectionContainer
import com.charles.livecaptionn.update.PlayUpdateNotice
import com.charles.livecaptionn.BuildConfig
import com.charles.livecaptionn.monetization.SubscriptionUiState
import com.charles.livecaptionn.monetization.ConsentUiState
import com.charles.livecaptionn.monetization.AdFreeStatus
import com.charles.livecaptionn.monetization.AdPlacementPolicy
import com.charles.livecaptionn.monetization.HomeAdBanner
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.settings.RecognitionLanguages

private enum class HomePage(val title: String) {
    HOME("바로번역"), GUIDE("사용 방법"), WALLET("내 시간"), SETTINGS("설정"), APPEARANCE("자막과 화면 테마"),
    COMIC("만화 번역"), PREVIEW("자막 미리 보기"), SUBSCRIPTION(
        AdPlacementPolicy.subscriptionTitle(BuildConfig.GMA_ADS_ENABLED)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    onRequestAudioPermission: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onHistory: () -> Unit,
    onOpenCaptions: () -> Unit,
    onReviewCaptions: () -> Unit,
    onOpenCaptionTools: () -> Unit,
    modifier: Modifier = Modifier,
    startPending: Boolean = false,
    audioPermissionSettingsRequired: Boolean = false,
    onEnableCaptionNotifications: (() -> Unit)? = null,
    subscription: SubscriptionUiState = SubscriptionUiState(),
    consent: ConsentUiState = ConsentUiState(),
    onMonthlySubscription: () -> Unit = {},
    onYearlySubscription: () -> Unit = {},
    onPrivacyOptions: () -> Unit = {},
    onRestoreSubscription: () -> Unit = {},
    allowUpdate: () -> Boolean = { false },
    onPauseResume: () -> Unit = {},
) {
    val context = LocalContext.current
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val comic by ComicSession.status.collectAsStateWithLifecycle()
    val sessionBusy = ui.runtime.running || ui.runtime.stopping || startPending
    val setup = ui.setupState(startPending, audioPermissionSettingsRequired)
    val automaticOnlineTranslation = ui.settings.task == CaptionTask.TRANSLATE
    val languageLabel = if (automaticOnlineTranslation || ui.settings.sourceLanguageCode == RecognitionLanguages.AUTO)
        "언어 자동 감지" else "${RecognitionLanguages.koreanLabel(ui.settings.sourceLanguageCode)} 고정"
    val inputLabel = if (ui.settings.audioSource == AudioSource.SYSTEM) "동영상 음성" else "마이크"
    val placementLabel = when (ui.settings.captionPlacement) {
        CaptionPlacement.SPLIT_SCREEN -> "분할 화면"
        CaptionPlacement.POPUP -> "팝업"
        CaptionPlacement.BUBBLE -> "버블 자막"
    }
    val selectionLabel = "$placementLabel · $inputLabel · $languageLabel"
    val images = viewModel.comicImages
    val imageState by images.state.collectAsStateWithLifecycle()
    val tabState = rememberSaveableStateHolder()
    var selectedTab by rememberSaveable {
        mutableStateOf(if (comic.active || imageState.running) HomePage.COMIC else HomePage.HOME)
    }
    var page by rememberSaveable { mutableStateOf(selectedTab) }
    val wallet by TimeWallet.state.collectAsStateWithLifecycle()
    val blocked = translationBlock(TimeWallet.enabled, wallet.signedIn, wallet.seconds, wallet.images)
    val working = sessionBusy || comic.active || imageState.running
    var guideTarget by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var fromSettings by rememberSaveable { mutableStateOf(false) }
    fun openHelpOrAccount(target: HomePage) {
        fromSettings = page == HomePage.SETTINGS
        page = target
    }
    val atTabs = page == HomePage.HOME || page == HomePage.COMIC
    fun switchTab(tab: HomePage) {
        selectedTab = tab
        page = tab
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissionState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val homeScroll = rememberScrollState()
    var expanded by rememberSaveable { mutableStateOf(false) }
    var scrollToDetails by remember { mutableStateOf(false) }
    var showPreparation by rememberSaveable { mutableStateOf(false) }
    var choosingTime by rememberSaveable { mutableStateOf(false) }
    val settingsScroll = rememberScrollState()
    val home = page == HomePage.HOME
    val back: () -> Unit = {
        when (page) {
            HomePage.GUIDE, HomePage.WALLET -> page = if (fromSettings) HomePage.SETTINGS else selectedTab
            HomePage.APPEARANCE, HomePage.SUBSCRIPTION -> page = HomePage.SETTINGS
            HomePage.COMIC -> switchTab(HomePage.HOME)
            else -> page = selectedTab
        }
    }
    BackHandler(enabled = !home, onBack = back)
    val action = ui.homeAction(startPending, setup)
    val previewUpdate = LocalPlayUpdates.current?.isPreview == true
    fun canShowUpdate(current: MainUiState): Boolean =
        !choosingTime && !startPending && !ComicSession.active && !images.running && allowUpdate() && (current.canStart || previewUpdate) &&
            !current.runtime.running && !current.runtime.stopping &&
            page == HomePage.HOME && !showPreparation
    val canPresentUpdate = canShowUpdate(ui)
    val canInterruptUpdate = { canShowUpdate(viewModel.state.value) }
    PlayUpdateNotice(canPresentUpdate, canInterruptUpdate)
    val primaryAction: () -> Unit = when (action.kind) {
        HomeActionKind.START -> if (blocked == null) onStart else { { openHelpOrAccount(HomePage.WALLET) } }
        HomeActionKind.STOP -> onStop
        HomeActionKind.AUDIO_PERMISSION -> onRequestAudioPermission
        HomeActionKind.OVERLAY_PERMISSION -> onOpenOverlaySettings
        HomeActionKind.BLOCKED -> { {} }
    }
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val lowHeight = with(density) { window.height.toDp() <= 460.dp }
    val contentWidth = if (lowHeight && with(density) { window.width.toDp() >= 656.dp }) 860.dp else 704.dp
    val titleStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
    val compactStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
    val title = if (page == HomePage.COMIC) "만화 번역기" else page.title
    val duration = ui.settings.duration
    val durationLabel = if (TimeWallet.enabled) "자동 종료 ${duration.label}" else duration.label
    val durationStyle = MaterialTheme.typography.labelLarge
    val canSetTime = !sessionBusy && !comic.active && !imageState.running
    val measurer = rememberTextMeasurer()
    val labelWidth = with(density) { measurer.measure(title, style = titleStyle, softWrap = false).size.width.toDp() }
    val compactWidth = with(density) { measurer.measure(title, style = compactStyle, softWrap = false).size.width.toDp() }
    val durationWidth = with(density) {
        measurer.measure(durationLabel, style = durationStyle, softWrap = false).size.width.toDp()
    }

    if (atTabs && choosingTime && canSetTime) {
        TranslationDurationDialog(duration, choose = {
            viewModel.selectDuration(it)
            choosingTime = false
        }, dismiss = { choosingTime = false })
    }

    if (home && showPreparation && !sessionBusy) {
        PreparationDialog(
            setup, action,
            onProceed = {
                if (action.kind == HomeActionKind.START) {
                    showPreparation = false
                }
                primaryAction()
            },
            onSplit = { viewModel.updateCaptionPlacement(CaptionPlacement.SPLIT_SCREEN) },
            onPreview = {
                showPreparation = false
                page = HomePage.PREVIEW
            },
            onDismiss = { showPreparation = false }
        )
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            BoxWithConstraints(
                Modifier.fillMaxWidth().windowInsetsPadding(TopAppBarDefaults.windowInsets),
                contentAlignment = Alignment.Center
            ) {
                val width = minOf(maxWidth, contentWidth)
                val actions = if (atTabs) 216.dp + durationWidth else 80.dp
                val stacked = atTabs && width < compactWidth + actions
                val compact = width < labelWidth + actions
                val pageHeading: @Composable (Modifier) -> Unit = { titleModifier ->
                    Text(title, modifier = titleModifier.padding(vertical = 4.dp).semantics { heading() },
                        style = if (compact) compactStyle else titleStyle)
                }
                Column(Modifier.widthIn(max = contentWidth).fillMaxWidth()) {
                    if (stacked) pageHeading(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = if (stacked) 48.dp else if (lowHeight) 52.dp else if (compact) 56.dp else 64.dp)
                            .padding(start = if (atTabs && !stacked) 18.dp else 6.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!atTabs) IconButton(onClick = back) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, "뒤로 가기")
                        }
                        if (!stacked) pageHeading(Modifier.weight(1f))
                        if (atTabs) {
                            if (stacked) Box(Modifier.weight(1f))
                            TextButton(
                                onClick = { choosingTime = true },
                                enabled = canSetTime,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("translation-duration")
                                    .semantics { contentDescription = "자동 종료 ${duration.label}" },
                            ) {
                                Icon(Icons.Outlined.Timer, null, Modifier.size(18.dp))
                                Text(durationLabel, style = durationStyle, modifier = Modifier.padding(start = 4.dp))
                            }
                            IconButton(onClick = { openHelpOrAccount(HomePage.GUIDE) }, enabled = !startPending) {
                                Icon(Icons.AutoMirrored.Outlined.HelpOutline, "사용 방법")
                            }
                            IconButton(onClick = onHistory) {
                                Icon(Icons.Outlined.History, if (home) "번역 기록" else "저장된 음성 번역 기록")
                            }
                            IconButton(onClick = { page = HomePage.SETTINGS }, enabled = !startPending) {
                                Icon(Icons.Outlined.Settings, "설정")
                            }
                        }
                    }
                    if (atTabs) {
                        // Give Korean fallback glyphs the full tab width. A wrap-content
                        // text box can round fractional glyph advances down by a pixel.
                        PrimaryTabRow(selectedTabIndex = if (home) 0 else 1) {
                            Tab(selected = home, onClick = { switchTab(HomePage.HOME) },
                                selectedContentColor = MaterialTheme.colorScheme.primary,
                                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("영상 번역", modifier = Modifier.fillMaxWidth(),
                                    fontWeight = if (home) FontWeight.Bold else FontWeight.Medium,
                                    textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall)
                            }
                            Tab(selected = !home, onClick = { switchTab(HomePage.COMIC) },
                                selectedContentColor = MaterialTheme.colorScheme.primary,
                                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                enabled = !startPending,
                                modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("만화 번역", modifier = Modifier.fillMaxWidth(),
                                    fontWeight = if (!home) FontWeight.Bold else FontWeight.Medium,
                                    textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    }
                }
            }
        },
        bottomBar = {
            if (home) Column(Modifier.fillMaxWidth()) {
                if (AdPlacementPolicy.canShowHomeBanner(
                    BuildConfig.GMA_ADS_ENABLED, consent.adsAllowed, subscription.status,
                    comic.active || imageState.running || !ui.canShowHomeOffer(startPending) || showPreparation,
                    mainScreen = true
                )) {
                    HomeAdBanner(visible = true)
                }
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (lowHeight) 4.dp else 12.dp),
                    contentAlignment = Alignment.Center) {
                    val button = Modifier.widthIn(max = contentWidth - 32.dp).fillMaxWidth()
                        .heightIn(min = if (lowHeight) 52.dp else 56.dp)
                    if (imageState.running) {
                        OutlinedButton(onClick = { switchTab(HomePage.COMIC) }, modifier = button) {
                            Text("이미지 번역 진행 상황 보기")
                        }
                    } else if (comic.active) {
                        OutlinedButton(onClick = { ComicSession.stop(context) }, modifier = button) {
                            Text("만화 번역 종료", style = MaterialTheme.typography.titleMedium)
                        }
                    } else if (blocked != null && !sessionBusy) {
                        Button(onClick = { openHelpOrAccount(HomePage.WALLET) }, modifier = button) {
                            Text(if (wallet.signedIn) blocked else "Google 로그인 · 첫 로그인 10분 무료")
                        }
                    } else if (action.kind == HomeActionKind.STOP) {
                        OutlinedButton(onClick = primaryAction, enabled = action.enabled, modifier = button) {
                            Text(action.homeLabel, style = MaterialTheme.typography.titleMedium)
                        }
                    } else {
                        Button(onClick = {
                            if (action.opensPreparation) showPreparation = true else primaryAction()
                        }, modifier = button, enabled = action.enabled || action.opensPreparation) {
                            Text(action.homeLabel, style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    ) { padding ->
        if (page == HomePage.COMIC) {
            tabState.SaveableStateProvider("comic") {
                ComicScreen(Modifier.fillMaxSize().padding(padding), ui, sessionBusy,
                    onOpenOverlaySettings, images, imageState, guideTarget,
                    { guideTarget = null }, { openHelpOrAccount(HomePage.WALLET) })
            }
            return@Scaffold
        }
        if (page == HomePage.WALLET && TimeWallet.enabled) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                val host = context as? android.app.Activity
                if (host != null) WalletPanel(host, working, back, onRestoreSubscription)
                else Text("계정 화면을 열 수 없습니다. 앱을 다시 열어 주세요.")
            }
            return@Scaffold
        }
        if (page == HomePage.PREVIEW) {
            Surface(Modifier.fillMaxSize().padding(padding)) { CaptionPreview(ui.settings, back) }
            return@Scaffold
        }
        if (!home) {
            val scroll = if (page == HomePage.SETTINGS) settingsScroll else rememberScrollState()
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(scroll).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (page) {
                    HomePage.APPEARANCE -> CaptionAppearance(ui, viewModel)
                    HomePage.SUBSCRIPTION -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(HomePage.SUBSCRIPTION.title, style = MaterialTheme.typography.titleMedium)
                            if (!BuildConfig.GMA_ADS_ENABLED) {
                                Text("이 버전에는 광고가 없습니다. 기존 구독은 자동으로 취소되지 않습니다.",
                                    style = MaterialTheme.typography.bodyMedium)
                            } else if (subscription.status == AdFreeStatus.ACTIVE) {
                                Text("광고 제거 구독이 활성화되어 있습니다.",
                                    style = MaterialTheme.typography.bodyMedium)
                            } else {
                                Text("홈 화면의 광고를 제거합니다. 실제 가격과 갱신 조건은 Google Play에서 확인해 주세요.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (subscription.purchaseReady && subscription.status == AdFreeStatus.INACTIVE) {
                                    listOf(
                                        subscription.monthly to onMonthlySubscription,
                                        subscription.yearly to onYearlySubscription
                                    ).forEach { (plan, purchase) ->
                                        if (plan != null && plan.price.isNotBlank()) {
                                            OutlinedButton(
                                                onClick = purchase,
                                                enabled = ui.canShowHomeOffer(startPending),
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                            ) { Text("${plan.label} · ${plan.price}") }
                                        }
                                    }
                                }
                                if (subscription.planMessage.isNotBlank()) {
                                    Text(subscription.planMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Text(subscription.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedButton(onClick = onRestoreSubscription, enabled = !sessionBusy,
                                shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text("구매 내역 다시 확인")
                            }
                            Text("구독 관리와 취소는 구매한 계정으로 Play 스토어를 열고 프로필 → 결제 및 정기 결제 → 정기 결제에서 진행하세요.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (consent.privacyOptionsRequired) {
                                TextButton(onClick = onPrivacyOptions) { Text("광고 개인정보 선택 변경") }
                            }
                        }
                    }
                    HomePage.GUIDE -> TranslationGuide(!working) { topic ->
                        when (topic) {
                            GuideTopic.VIDEO, GuideTopic.MIC -> {
                                viewModel.selectAudioSource(if (topic == GuideTopic.MIC) AudioSource.MIC else AudioSource.SYSTEM)
                                if (topic == GuideTopic.VIDEO) viewModel.selectCaptionTask(CaptionTask.TRANSLATE)
                                switchTab(HomePage.HOME)
                            }
                            GuideTopic.COMIC, GuideTopic.IMAGES -> {
                                guideTarget = topic == GuideTopic.IMAGES
                                switchTab(HomePage.COMIC)
                            }
                        }
                    }
                    HomePage.SETTINGS -> {
                        SettingsEntry("사용 방법", "영상 자막, 마이크, 만화와 이미지 저장") {
                            openHelpOrAccount(HomePage.GUIDE)
                        }
                        if (TimeWallet.enabled) {
                            SettingsEntry("내 시간", if (wallet.signedIn)
                                "남은 시간 ${wallet.remainingTime} · 이미지 ${wallet.remainingImages}"
                                else "Google 로그인 · 첫 로그인 10분 무료") { openHelpOrAccount(HomePage.WALLET) }
                        }
                        if (!sessionBusy) {
                            SettingsEntry("만화 번역", "화면의 말풍선 번역 또는 이미지 번역과 저장") {
                                switchTab(HomePage.COMIC)
                            }
                        }
                        Text("자막 설정", style = MaterialTheme.typography.titleMedium)
                        SettingsEntry("자막과 화면 테마", "${ui.settings.textSizeSp.toInt()}sp · $placementLabel") {
                            page = HomePage.APPEARANCE
                        }
                        SettingsEntry("사용자 용어집 · 자막 프리셋", "저장한 용어와 자주 쓰는 자막 설정", onOpenCaptionTools)
                        HorizontalDivider()
                        Text("기록 및 개인정보", style = MaterialTheme.typography.titleMedium)
                        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                            Column(Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("이전에 저장한 번역 기록만 표시합니다.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    OutlinedButton(
                                        onClick = onHistory,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                        shape = MaterialTheme.shapes.medium
                                    ) { Text("저장된 번역 기록 관리") }
                            }
                        }
                        Text("만화는 기기에서 읽고 온라인 번역에 동의할 때만 인식한 글자를 전송합니다. 화면과 대사는 기록에 저장하지 않습니다. 저장한 이미지는 갤러리의 LiveTranscribe 앨범에서 확인하세요.")
                        Text("음성은 매번 동의를 받은 후 앱 번역 서버를 거쳐 OpenAI로 전송합니다. 온라인 자막은 기록에 저장하지 않으며 음성·자막을 광고·결제 요청에 포함하지 않습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = {
                            try {
                                context.startActivity(Intent(Intent.ACTION_VIEW,
                                    Uri.parse("https://hebi10.github.io/LiveTranscribe-Android/privacy-policy.html")))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, "브라우저를 찾을 수 없습니다. 아래 문의 주소를 이용하세요. (WEB-01)",
                                    Toast.LENGTH_LONG).show()
                            } catch (_: SecurityException) {
                                Toast.makeText(context, "방침을 열 수 없습니다. 아래 문의 주소를 이용하세요. (WEB-01)",
                                    Toast.LENGTH_LONG).show()
                            }
                        }) { Text("개인정보처리방침 (외부 브라우저)") }
                        SelectionContainer {
                            Text("문의  asdlkj0104@gmail.com", style = MaterialTheme.typography.bodyMedium)
                        }
                        Text("문의 시 앱 버전과 오류 코드만 알려 주세요. 음성, 자막과 개인정보는 보내지 마세요.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        HorizontalDivider()
                        SettingsEntry(
                            HomePage.SUBSCRIPTION.title,
                            if (BuildConfig.GMA_ADS_ENABLED) "구독 상태와 구매 내역 확인"
                            else "광고 없는 버전입니다. 기존 구독은 자동으로 취소되지 않습니다."
                        ) {
                            page = HomePage.SUBSCRIPTION
                        }
                        HorizontalDivider()
                        AppVersionSettings(available = !imageState.running && ui.canShowHomeOffer(startPending) && allowUpdate())
                    }
                    else -> Unit
                }
            }
            return@Scaffold
        }
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter
        ) {
            val availableHeight = maxHeight
            Column(
                modifier = Modifier.widthIn(max = contentWidth)
                    .fillMaxSize().verticalScroll(homeScroll)
                    .padding(horizontal = if (maxWidth < 350.dp) 12.dp else 18.dp, vertical = if (lowHeight) 2.dp else 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (TimeWallet.enabled && wallet.signedIn) {
                    SettingsEntry("남은 시간 ${wallet.remainingTime}", "이미지 ${wallet.remainingImages} · 내 시간") {
                        openHelpOrAccount(HomePage.WALLET)
                    }
                }
                if (imageState.running) {
                    SettingsEntry("이미지 번역 중", imageState.summary) { switchTab(HomePage.COMIC) }
                    return@Column
                }
                if (comic.active) {
                    SettingsEntry("만화 번역 중", comic.message) { switchTab(HomePage.COMIC) }
                    return@Column
                }
                if (sessionBusy) {
                    val display = splitCaptionPresentation(ui.runtime, ui.settings, startPending)
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.large) {
                        Column(Modifier.fillMaxWidth().padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (display.reconnecting) CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp), strokeWidth = 2.dp
                                )
                                Text(display.status, style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold)
                            }
                            Text(selectionLabel, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (ui.runtime.running && !ui.runtime.stopping && !startPending) {
                                Button(onClick = onPauseResume,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                    Text(if (ui.runtime.paused) "재개" else "일시정지")
                                }
                            }
                            if (ui.settings.captionPlacement == CaptionPlacement.SPLIT_SCREEN) {
                                TextButton(onClick = onOpenCaptions, enabled = !startPending && !ui.runtime.stopping,
                                    modifier = Modifier.heightIn(min = 48.dp)) { Text("분할 자막 화면 열기") }
                            }
                        }
                    }
                }
                ui.runtime.lastError?.takeIf { it.isNotBlank() }?.let {
                    AppStatusMessage(message = it, isError = true)
                    val errorCode = ui.captionErrorCode(it)
                    if (errorCode != null) Text("자막 오류 · $errorCode", style = MaterialTheme.typography.labelMedium)
                    if (!sessionBusy) {
                        TextButton(onClick = viewModel::dismissSessionError,
                            modifier = Modifier.heightIn(min = 48.dp)) { Text("닫기") }
                    }
                }
                ui.runtime.restartNotice?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                val details: @Composable () -> Unit = {
                    val summaryLanguage = if (density.fontScale > 1.25f) languageLabel.removePrefix("언어 ")
                        else languageLabel
                    DetailsButton("$summaryLanguage · 온라인", expanded) {
                        expanded = !expanded
                        scrollToDetails = expanded
                    }
                }
                if (sessionBusy) details() else {
                    HomeStudio(ui.settings, availableHeight, viewModel::selectCaptionTask,
                        viewModel::selectAudioSource, viewModel::updateCaptionPlacement,
                        onPreview = { page = HomePage.PREVIEW }, details = details)
                    if (ui.hasLastCaptions) {
                        OutlinedButton(onClick = onReviewCaptions,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text("마지막 자막 보기")
                        }
                        Text("최근 40개까지 잠시 보관합니다. 새로 시작하거나 앱 프로세스가 종료되면 사라집니다.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (expanded) {
                    var panelHeight by remember { mutableIntStateOf(0) }
                    // Wait until the first layout has measured the panel before starting the animation.
                    if (scrollToDetails && panelHeight > 0) {
                        LaunchedEffect(Unit) {
                            // Keep the disclosure and first choices visible even if the panel is taller than the screen.
                            val header = with(density) { 64.dp.roundToPx() }
                            val overflow = (panelHeight + header - homeScroll.viewportSize).coerceAtLeast(0)
                            val destination = (homeScroll.maxValue - overflow).coerceAtLeast(0)
                            try {
                                homeScroll.animateScrollTo(destination)
                            } finally {
                                scrollToDetails = false
                            }
                        }
                    }
                    Surface(Modifier.fillMaxWidth().onSizeChanged { panelHeight = it.height },
                        color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
                        Column(Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("음성 언어", style = MaterialTheme.typography.titleMedium)
                            if (!automaticOnlineTranslation) HomeChoices(
                                listOf(RecognitionLanguages.AUTO to "자동 감지", "ja" to "일본어", "en" to "영어"),
                                ui.settings.sourceLanguageCode, !sessionBusy, viewModel::selectSourceLanguage
                            )
                            Text(if (ui.settings.task == CaptionTask.TRANSLATE) "한국어로 번역" else "인식한 언어로 자막 표시",
                                fontWeight = FontWeight.Medium)
                            SetupGuidanceText(when {
                                automaticOnlineTranslation -> "입력 언어를 자동으로 감지하고 한국어 자막만 표시합니다."
                                ui.settings.sourceLanguageCode == RecognitionLanguages.AUTO ->
                                    "음성을 구간별로 감지합니다. 짧거나 여러 언어가 섞인 발화는 정확하지 않을 수 있습니다."
                                else -> "선택한 언어로 인식합니다. 여러 언어가 섞이면 자동 감지를 선택하세요."
                            })
                            HorizontalDivider()
                            Text("$inputLabel · $placementLabel", style = MaterialTheme.typography.titleMedium)
                            SetupGuidanceText(if (ui.settings.audioSource == AudioSource.SYSTEM)
                                "시작할 때마다 화면 공유를 확인합니다. 캡처를 허용한 다른 앱의 소리도 섞일 수 있습니다."
                                else "마이크로 들어오는 주변 음성을 사용합니다.")
                            SetupGuidanceText(when (ui.settings.captionPlacement) {
                                CaptionPlacement.SPLIT_SCREEN -> "두 화면의 경계선을 끌어 크기를 조절하세요."
                                CaptionPlacement.POPUP -> "영상 위에서 자막창을 옮기거나 크기를 조절할 수 있습니다."
                                CaptionPlacement.BUBBLE -> "버블을 누르면 자막 설정이 열립니다. 끌었다 놓으면 가까운 화면 가장자리에 붙습니다."
                            })
                            if (sessionBusy) SetupGuidanceText("화면 배치는 종료 후 바꿀 수 있습니다.")
                            if (!sessionBusy && ui.settings.captionPlacement == CaptionPlacement.SPLIT_SCREEN) {
                                TextButton(onClick = onOpenCaptions, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text("분할 자막 화면 열기")
                                }
                            }
                            if (setup.isVisible && setup.isComplete) {
                                StartSetupGuidance(setup)
                                if (onEnableCaptionNotifications != null) {
                                    TextButton(onClick = onEnableCaptionNotifications,
                                        modifier = Modifier.heightIn(min = 48.dp)) { Text("알림에서 자막 제어 켜기") }
                                }
                            }
                            ui.runtime.information?.let { SetupGuidanceText(it) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreparationDialog(
    setup: MainSetupState,
    action: HomeActionState,
    onProceed: () -> Unit,
    onSplit: () -> Unit,
    onPreview: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(16.dp).widthIn(max = 480.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (setup.nextStep == SetupStep.CLOUD_RELAY) "온라인 자막 이용 불가" else "시작 준비",
                        Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold)
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, "닫기") }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (setup.nextStep == SetupStep.CLOUD_RELAY) {
                        Text(onlineUnavailableMessage(), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = onPreview, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Outlined.PlayCircleOutline, null, Modifier.size(20.dp))
                            Text("예문 미리 보기", Modifier.padding(start = 6.dp))
                        }
                    } else {
                        StartSetupGuidance(setup)
                        if (setup.nextStep == SetupStep.OVERLAY_PERMISSION) {
                            TextButton(onClick = onSplit, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("분할 화면으로 변경")
                            }
                        }
                    }
                }
                val unavailable = setup.nextStep == SetupStep.CLOUD_RELAY
                Button(
                    onClick = if (unavailable) onDismiss else onProceed,
                    enabled = unavailable || action.enabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) {
                    Text(if (unavailable) "닫기" else action.label, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun SettingsEntry(title: String, detail: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick, modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StartSetupGuidance(setup: MainSetupState) {
    var showAllDetails by rememberSaveable(setup.isComplete) { mutableStateOf(false) }
    val visibleSteps = setup.visibleChecklistSteps(showAllDetails)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!setup.isComplete) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text("권한 확인",
                style = MaterialTheme.typography.titleMedium)
            Text("${setup.completedSteps}/${setup.totalSteps} 완료",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!setup.isComplete) LinearProgressIndicator(
            progress = { setup.completedSteps.toFloat() / setup.totalSteps },
            modifier = Modifier.fillMaxWidth()
        )
        if (setup.isComplete) {
            TextButton(
                onClick = { showAllDetails = !showAllDetails },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(if (showAllDetails) "준비 항목 접기" else "준비 완료 · 항목 확인")
                Icon(if (showAllDetails) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null)
            }
        }

        if (visibleSteps.isNotEmpty()) {
            val audioReady = setup.audioPermissionAction == AudioPermissionAction.GRANTED
            val audioNext = setup.nextStep == SetupStep.AUDIO_PERMISSION
            if (SetupStep.AUDIO_PERMISSION in visibleSteps) SetupChecklistItem(
                title = "1. 음성 캡처 권한",
                status = when {
                    audioReady -> "허용 완료"
                    setup.audioPermissionAction == AudioPermissionAction.OPEN_SETTINGS -> "앱 설정에서 재허용 필요"
                    else -> "허용 필요"
                },
                completed = audioReady,
                next = audioNext
            ) {
                if (audioNext) SetupGuidanceText(setup.audioPermissionGuidance())
            }
            if (SetupStep.OVERLAY_PERMISSION in visibleSteps) {
                val overlayNext = setup.nextStep == SetupStep.OVERLAY_PERMISSION
                SetupChecklistItem(
                    title = "2. 다른 앱 위에 자막 표시",
                    status = if (setup.overlayPermissionNeeded) "허용 필요" else "허용 완료",
                    completed = !setup.overlayPermissionNeeded,
                    next = overlayNext
                ) {
                    if (overlayNext) SetupGuidanceText(setup.overlayPermissionGuidance())
                }
            }
            val relayAvailable = setup.cloudRelayAvailable
            if (SetupStep.CLOUD_RELAY in visibleSteps) SetupChecklistItem(
                title = "${setup.totalSteps}. 온라인 자막 연결",
                status = if (relayAvailable) "시작할 때 연결 확인" else "미연결",
                completed = relayAvailable,
                next = setup.nextStep == SetupStep.CLOUD_RELAY
            )
        }
        if (!setup.isComplete) {
            TextButton(
                onClick = { showAllDetails = !showAllDetails },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(if (showAllDetails) "전체 준비 항목 접기" else "전체 준비 항목 보기")
                Icon(if (showAllDetails) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null)
            }
        }
    }
}

@Composable
private fun SetupGuidanceText(message: String) {
    Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SetupChecklistItem(
    title: String,
    status: String,
    completed: Boolean,
    next: Boolean,
    warning: Boolean = false,
    content: @Composable () -> Unit = {}
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (next) MaterialTheme.colorScheme.surfaceContainerHigh
            else MaterialTheme.colorScheme.surfaceContainer
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(if (completed) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                contentDescription = null, modifier = Modifier.padding(top = 2.dp),
                tint = when {
                    warning -> MaterialTheme.colorScheme.error
                    completed || next -> MaterialTheme.colorScheme.onSurface
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                })
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                    Text(title, style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (next) FontWeight.SemiBold else FontWeight.Normal)
                    Text(status, style = MaterialTheme.typography.bodySmall,
                        color = if (warning) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                content()
            }
        }
    }
}
