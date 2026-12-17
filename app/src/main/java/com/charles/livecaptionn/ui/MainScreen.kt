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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Subtitles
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
import androidx.compose.material3.Surface
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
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
import androidx.compose.ui.platform.LocalDensity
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
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.settings.RecognitionLanguages
import com.charles.livecaptionn.speech.RecognitionStatus
import com.charles.livecaptionn.translation.ModelSetupStage

private enum class HomePage(val title: String) {
    HOME("실시간 영상 번역"), SETTINGS("설정"), APPEARANCE("자막과 화면 테마"),
    PREVIEW("자막 미리 보기"), ENGINE("모델과 API 키"), SUBSCRIPTION("광고 제거 구독")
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
    onCancelModelPreparation: () -> Unit,
    onSaveOpenAiApiKey: (String) -> Unit,
    onRemoveOpenAiApiKey: () -> Unit,
    startPending: Boolean = false,
    audioPermissionSettingsRequired: Boolean = false,
    onEnableCaptionNotifications: (() -> Unit)? = null,
    subscription: SubscriptionUiState = SubscriptionUiState(),
    consent: ConsentUiState = ConsentUiState(),
    onMonthlySubscription: () -> Unit = {},
    onYearlySubscription: () -> Unit = {},
    onPrivacyOptions: () -> Unit = {},
    onRestoreSubscription: () -> Unit = {},
    modifier: Modifier = Modifier,
    allowUpdate: () -> Boolean = { false },
    onPauseResume: () -> Unit = {},
) {
    val context = LocalContext.current
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val sessionBusy = ui.runtime.running || ui.runtime.stopping || startPending
    val setup = ui.setupState(startPending, audioPermissionSettingsRequired)
    val automaticOnlineTranslation = ui.usesOpenAi && ui.settings.task == CaptionTask.TRANSLATE
    val languageLabel = if (automaticOnlineTranslation || ui.settings.sourceLanguageCode == RecognitionLanguages.AUTO)
        "언어 자동 감지" else "${RecognitionLanguages.koreanLabel(ui.settings.sourceLanguageCode)} 고정"
    val inputLabel = if (ui.settings.audioSource == AudioSource.SYSTEM) "동영상 음성" else "마이크"
    val placementLabel = when (ui.settings.captionPlacement) {
        CaptionPlacement.SPLIT_SCREEN -> "분할 화면"
        CaptionPlacement.POPUP -> "팝업"
        CaptionPlacement.BUBBLE -> "버블 자막"
    }
    val selectionLabel = "$placementLabel · $inputLabel · $languageLabel"
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissionState()
                viewModel.refreshModelPreparationState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var page by rememberSaveable { mutableStateOf(HomePage.HOME) }
    val homeScroll = rememberScrollState()
    val settingsScroll = rememberScrollState()
    val home = page == HomePage.HOME
    val back: () -> Unit = {
        page = when (page) {
            HomePage.ENGINE, HomePage.APPEARANCE, HomePage.SUBSCRIPTION -> HomePage.SETTINGS
            else -> HomePage.HOME
        }
    }
    BackHandler(enabled = !home, onBack = back)
    val action = ui.homeAction(startPending, setup)
    var showOpenAiKeyEntry by remember { mutableStateOf(false) }
    var showOpenAiKeyRemoval by remember { mutableStateOf(false) }
    val previewUpdate = LocalPlayUpdates.current?.isPreview == true
    fun canShowUpdate(current: MainUiState): Boolean =
        !startPending && allowUpdate() && (current.canStart || previewUpdate) &&
            !current.runtime.running && !current.runtime.stopping && !current.openAiKeyBusy &&
            current.activeModelDownload == null && page == HomePage.HOME &&
            !showOpenAiKeyEntry && !showOpenAiKeyRemoval
    val canPresentUpdate = canShowUpdate(ui)
    val canInterruptUpdate = { canShowUpdate(viewModel.state.value) }
    PlayUpdateNotice(canPresentUpdate, canInterruptUpdate, installNotice = false)
    val primaryAction: () -> Unit = when (action.kind) {
        HomeActionKind.START -> onStart
        HomeActionKind.STOP -> onStop
        HomeActionKind.AUDIO_PERMISSION -> onRequestAudioPermission
        HomeActionKind.OVERLAY_PERMISSION -> onOpenOverlaySettings
        HomeActionKind.OPEN_AI_KEY -> { { showOpenAiKeyEntry = true } }
        HomeActionKind.PREPARE_MODELS -> viewModel::prepareSelectedTranslationModel
        HomeActionKind.PAUSE_DOWNLOAD -> onCancelModelPreparation
        HomeActionKind.BLOCKED -> { {} }
    }
    val canRemoveOpenAiKey = !ui.openAiKeyBusy && (!sessionBusy ||
        (ui.runtime.running || ui.runtime.stopping) &&
        ui.runtime.processingEngine == CaptionProcessingEngine.OPENAI)
    val statusLabel = when {
        ui.runtime.stopping -> ui.runtime.phaseLabel
        startPending -> "권한 확인 및 시작 준비 중"
        ui.runtime.running || ui.runtime.status == RecognitionStatus.ERROR -> ui.runtime.phaseLabel
        ui.canStart -> "시작 가능"
        else -> "시작 준비 필요"
    }
    val titleStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
    val titleWidth = rememberTextMeasurer().measure(page.title, style = titleStyle, softWrap = false).size.width
    val labelWidth = with(LocalDensity.current) { titleWidth.toDp() }

    if (showOpenAiKeyEntry && !sessionBusy && !ui.openAiKeyBusy) {
        OpenAiApiKeyDialog(
            hasRegisteredKey = ui.hasOpenAiApiKey,
            onSave = { key ->
                showOpenAiKeyEntry = false
                onSaveOpenAiApiKey(key)
            },
            onDismiss = { showOpenAiKeyEntry = false }
        )
    }
    if (showOpenAiKeyRemoval && ui.hasOpenAiApiKey && canRemoveOpenAiKey) {
        RemoveOpenAiApiKeyDialog(
            onRemove = {
                showOpenAiKeyRemoval = false
                onRemoveOpenAiApiKey()
            },
            onDismiss = { showOpenAiKeyRemoval = false }
        )
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            BoxWithConstraints(Modifier.fillMaxWidth().windowInsetsPadding(TopAppBarDefaults.windowInsets)) {
                val sideWidth = if (home) 96.dp else 48.dp
                val compact = maxWidth < labelWidth + sideWidth * 2 + 24.dp
                Row(
                    Modifier.fillMaxWidth().heightIn(min = TopAppBarDefaults.TopAppBarExpandedHeight)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!home) {
                        IconButton(onClick = back) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, "뒤로 가기")
                        }
                    } else if (!compact) {
                        Box(Modifier.width(sideWidth).padding(start = 12.dp)) {
                            Icon(Icons.Outlined.Subtitles, null)
                        }
                    }
                    // Give the title the decorative icon's space before allowing it to wrap.
                    Text(
                        page.title,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 6.dp)
                            .semantics { heading() },
                        style = if (compact) MaterialTheme.typography.titleMedium else titleStyle,
                        fontWeight = FontWeight.Bold,
                        textAlign = if (compact) TextAlign.Start else TextAlign.Center
                    )
                    if (home) {
                        IconButton(onClick = onHistory) {
                            Icon(Icons.Outlined.History, "번역 기록")
                        }
                        IconButton(onClick = { page = HomePage.SETTINGS }, enabled = !startPending) {
                            Icon(Icons.Outlined.Settings, "설정")
                        }
                    } else if (!compact) {
                        Spacer(Modifier.width(sideWidth))
                    }
                }
            }
        },
        bottomBar = {
            if (home) Column(Modifier.fillMaxWidth()) {
                PlayUpdateNotice(canPresentUpdate, canInterruptUpdate, installNotice = true)
                if (AdPlacementPolicy.canShowHomeBanner(
                    BuildConfig.GMA_ADS_ENABLED, consent.adsAllowed, subscription.status,
                    !ui.canShowHomeOffer(startPending) || showOpenAiKeyEntry || showOpenAiKeyRemoval,
                    mainScreen = true
                )) {
                    HomeAdBanner(visible = true)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surface,
                    shape = RectangleShape
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (action.kind == HomeActionKind.START &&
                            ui.settings.audioSource == AudioSource.SYSTEM) {
                            Text("동영상 음성은 시작할 때마다 화면 공유 확인이 필요합니다.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (action.kind == HomeActionKind.STOP || action.kind == HomeActionKind.PAUSE_DOWNLOAD) {
                            OutlinedButton(
                                shape = RoundedCornerShape(8.dp),
                                onClick = primaryAction,
                                enabled = action.enabled,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) { Text(action.label) }
                        } else {
                            Button(
                                shape = RoundedCornerShape(8.dp),
                                onClick = primaryAction,
                                enabled = action.enabled,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) { Text(action.label) }
                        }
                    }
                }
            }
        }
    ) { padding ->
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
                            Text("광고 제거 구독", style = MaterialTheme.typography.titleMedium)
                            if (subscription.status == AdFreeStatus.ACTIVE) {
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
                                shape = RectangleShape, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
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
                    HomePage.ENGINE -> {
                        Text("오프라인 모델", style = MaterialTheme.typography.titleMedium)
                        for ((task, model) in listOf(CaptionTask.TRANSCRIBE to ui.recognitionModel,
                            CaptionTask.TRANSLATE to ui.translationModel)) {
                            val state = MainSetupState(modelTask = task, modelStage = model.stage,
                                downloadedBytes = model.downloadedBytes, totalBytes = model.totalBytes)
                            Text("${task.optionLabel} · ${state.modelStatusLabel()}")
                            state.modelRemainingLabel()?.let { Text(it) }
                        }
                        Text("홈에서 작업을 고르면 필요한 파일만 내려받습니다.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        HorizontalDivider()
                        Text("OpenAI API 키", style = MaterialTheme.typography.titleMedium)
                        Text(if (ui.hasOpenAiApiKey) "키 등록됨 · 연결은 시작할 때 확인합니다."
                            else "키가 없습니다. 등록하면 내 API 프로젝트에 사용 요금이 청구될 수 있습니다.")
                        OutlinedButton(onClick = { showOpenAiKeyEntry = true },
                            enabled = !sessionBusy && !ui.openAiKeyBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(if (ui.hasOpenAiApiKey) "API 키 변경" else "API 키 등록")
                        }
                        if (ui.hasOpenAiApiKey) TextButton(
                            onClick = { showOpenAiKeyRemoval = true }, enabled = canRemoveOpenAiKey
                        ) { Text("API 키 삭제") }
                        ui.openAiKeyError?.let { AppStatusMessage(message = it, isError = true) }
                    }
                    HomePage.SETTINGS -> {
                        Text("자막 설정", style = MaterialTheme.typography.titleMedium)
                        SettingsEntry("자막과 화면 테마", "${ui.settings.textSizeSp.toInt()}sp · $placementLabel") {
                            page = HomePage.APPEARANCE
                        }
                        SettingsEntry("사용자 용어집 · 자막 프리셋", "번역 용어와 자주 쓰는 설정", onOpenCaptionTools)
                        SettingsEntry("모델과 API 키", if (ui.usesOpenAi) "OpenAI" else "오프라인") {
                            page = HomePage.ENGINE
                        }
                        HorizontalDivider()
                        Text("기록 및 개인정보", style = MaterialTheme.typography.titleMedium)
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                            Column(Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SettingToggle("오프라인 번역 기록 저장", ui.settings.saveHistory,
                                        viewModel::updateSaveHistory)
                                    Text("기록 저장 기본값은 꺼짐입니다. 저장을 꺼도 기존 기록은 남으며 기록 화면에서 삭제할 수 있습니다.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    OutlinedButton(
                                        onClick = onHistory,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                        shape = RectangleShape
                                    ) { Text("저장된 번역 기록 관리") }
                            }
                        }
                        Text("오프라인 엔진은 기기에서 처리합니다. OpenAI 엔진은 동의한 세션의 음성을 OpenAI에 직접 전송합니다. 앱은 온라인 자막을 기록에 저장하지 않습니다. 음성·자막은 광고·결제 요청에 포함하지 않습니다.",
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
                        Text("문의 시 앱 버전과 오류 코드만 알려 주세요. 음성, 자막과 API 키는 보내지 마세요.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        HorizontalDivider()
                        SettingsEntry("광고 제거 구독", "구독 상태와 구매 내역 확인") {
                            page = HomePage.SUBSCRIPTION
                        }
                        HorizontalDivider()
                        AppVersionSettings(available = ui.canShowHomeOffer(startPending) && allowUpdate())
                    }
                    else -> Unit
                }
            }
            return@Scaffold
        }
        Column(
            modifier = Modifier.fillMaxSize().padding(padding)
                .verticalScroll(homeScroll)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                if (ui.usesOpenAi) "OpenAI 실시간 자막" else "기기 내 실시간 자막",
                modifier = Modifier.align(Alignment.CenterHorizontally),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            CaptionProcessingSettings(
                ui = ui,
                canChange = !sessionBusy && !ui.openAiKeyBusy,
                canRemoveKey = canRemoveOpenAiKey,
                onTask = viewModel::selectCaptionTask,
                onEngine = viewModel::selectProcessingEngine,
                onEditKey = { showOpenAiKeyEntry = true },
                onRemoveKey = { showOpenAiKeyRemoval = true }
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!setup.isVisible) {
                        val engine = if (ui.runtime.running || ui.runtime.stopping)
                            ui.runtime.processingEngine else ui.settings.processingEngine
                        val task = if (ui.runtime.running || ui.runtime.stopping)
                            ui.runtime.captionTask else ui.settings.task
                        Text("${engine.optionLabel} · ${task.optionLabel}",
                            style = MaterialTheme.typography.titleMedium)
                        Text(selectionLabel, fontWeight = FontWeight.Medium)
                        Text(statusLabel, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (ui.runtime.running && !ui.runtime.stopping) {
                            OutlinedButton(onClick = onPauseResume, modifier = Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp)) {
                                Text(if (ui.runtime.paused) "다시 시작" else "일시정지")
                            }
                        }
                    } else {
                        Text(selectionLabel, style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium)
                        OutlinedButton(
                            onClick = { page = HomePage.PREVIEW },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(8.dp)
                        ) { Text("자막 화면 미리 보기") }
                    }
                    ui.runtime.lastError?.takeIf { it.isNotBlank() }?.let {
                        AppStatusMessage(message = it, isError = true)
                        val errorCode = when {
                            ui.runtime.processingEngine == CaptionProcessingEngine.OPENAI -> "CAP-03"
                            ui.settings.audioSource == AudioSource.MIC -> "CAP-02"
                            else -> "CAP-01"
                        }
                        Text("자막 오류 · $errorCode", style = MaterialTheme.typography.labelMedium)
                        if (!sessionBusy && ui.usesOpenAi && ui.runtime.processingEngine == CaptionProcessingEngine.OPENAI) {
                            TextButton(onClick = { viewModel.selectProcessingEngine(CaptionProcessingEngine.OFFLINE) },
                                modifier = Modifier.heightIn(min = 48.dp)) { Text("오프라인으로 전환") }
                        }
                    }
                    ui.runtime.captureHint?.takeIf {
                        ui.runtime.lastError.isNullOrBlank() && !ui.runtime.stopping &&
                            !ui.runtime.paused && it.isNotBlank()
                    }?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    ui.runtime.restartNotice?.let {
                        Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ui.runtime.information?.let {
                        Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (setup.isVisible) {
                        StartSetupGuidance(setup)
                        if (setup.nextStep == SetupStep.OVERLAY_PERMISSION) {
                            TextButton(onClick = { viewModel.updateCaptionPlacement(CaptionPlacement.SPLIT_SCREEN) },
                                modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("분할 화면으로 변경")
                            }
                        }
                        if (setup.isComplete && onEnableCaptionNotifications != null) {
                            TextButton(onClick = onEnableCaptionNotifications,
                                modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("알림에서 자막 제어 켜기")
                            }
                        }
                    }
                    if (action.kind != HomeActionKind.PAUSE_DOWNLOAD) {
                        ui.activeModelDownload?.let { (task, download) ->
                            Text("${task.optionLabel} 모델 다운로드 중", style = MaterialTheme.typography.titleSmall)
                            ModelDownloadProgress(MainSetupState(
                                modelStage = ModelSetupStage.DOWNLOADING,
                                downloadedBytes = download.downloadedBytes,
                                totalBytes = download.totalBytes,
                                modelTask = task
                            ))
                            OutlinedButton(onClick = onCancelModelPreparation, shape = RectangleShape,
                                modifier = Modifier.heightIn(min = 48.dp)) { Text("다운로드 일시 중지") }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("화면 배치", style = MaterialTheme.typography.titleMedium)
                HomeChoices(placements, ui.settings.captionPlacement, !sessionBusy, viewModel::updateCaptionPlacement)
                Text(when (ui.settings.captionPlacement) {
                    CaptionPlacement.SPLIT_SCREEN -> "영상과 자막 사이의 경계선을 끌어 크기를 조절하세요."
                    CaptionPlacement.POPUP -> "영상 위에서 자막창을 옮기거나 크기를 조절할 수 있습니다."
                    CaptionPlacement.BUBBLE -> "버블을 옮기거나 눌러 자막 표시 방법을 바꿀 수 있습니다."
                }, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (sessionBusy) Text("화면 배치는 종료 후 바꿀 수 있습니다.",
                    style = MaterialTheme.typography.bodySmall)
                if (ui.settings.captionPlacement == CaptionPlacement.SPLIT_SCREEN) {
                    TextButton(onClick = onOpenCaptions, enabled = !startPending && !ui.runtime.stopping,
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("분할 자막 화면 열기") }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("음성 입력", style = MaterialTheme.typography.titleMedium)
                HomeChoices(listOf(AudioSource.SYSTEM to "동영상 음성", AudioSource.MIC to "마이크"),
                    ui.settings.audioSource, !sessionBusy, viewModel::selectAudioSource)
                Text(if (ui.settings.audioSource == AudioSource.SYSTEM)
                    "캡처를 허용한 앱의 소리를 인식합니다. 다른 앱의 소리도 섞일 수 있습니다."
                    else "마이크로 들어오는 주변 음성을 사용합니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("음성 언어", style = MaterialTheme.typography.titleMedium)
                if (!automaticOnlineTranslation) HomeChoices(
                    listOf(RecognitionLanguages.AUTO to "자동 감지", "ja" to "일본어", "en" to "영어"),
                    ui.settings.sourceLanguageCode, !sessionBusy, viewModel::selectSourceLanguage
                )
                Text(if (ui.settings.task == CaptionTask.TRANSLATE) "번역 결과: 한국어" else "인식한 언어로 자막 표시",
                    fontWeight = FontWeight.Medium)
                Text(
                    if (automaticOnlineTranslation)
                        "OpenAI가 입력 언어를 자동으로 감지하고 한국어 자막만 표시합니다."
                    else if (ui.settings.sourceLanguageCode == RecognitionLanguages.AUTO)
                        "음성을 구간별로 감지합니다. 짧거나 여러 언어가 섞인 발화는 정확하지 않을 수 있습니다."
                    else "선택한 언어로 인식합니다. 여러 언어가 섞이면 자동 감지를 선택하세요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (ui.hasLastCaptions && !startPending) {
                HorizontalDivider()
                TextButton(onClick = onReviewCaptions,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("마지막 자막 보기")
                }
                Text("최근 40개까지 잠시 보관합니다. 새로 시작하거나 앱 프로세스가 종료되면 사라집니다.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SettingsEntry(title: String, detail: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick, modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StartSetupGuidance(setup: MainSetupState) {
    var showAllDetails by rememberSaveable(setup.isComplete) { mutableStateOf(false) }
    val deviceContext = LocalContext.current
    val visibleSteps = setup.visibleChecklistSteps(showAllDetails)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!setup.isComplete) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text("시작 준비", style = MaterialTheme.typography.titleMedium)
            Text("${setup.completedSteps}/${setup.totalSteps} 완료",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!setup.isComplete) LinearProgressIndicator(
            progress = { setup.completedSteps.toFloat() / setup.totalSteps },
            modifier = Modifier.fillMaxWidth()
        )
        if (setup.isComplete) {
            if (setup.openAiKeyRegistered == true) {
                Text("키 등록됨 · OpenAI 연결은 시작할 때 확인합니다.",
                    style = MaterialTheme.typography.bodySmall)
            }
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
            val keyRegistered = setup.openAiKeyRegistered
            if (SetupStep.OPEN_AI_KEY in visibleSteps && keyRegistered != null) SetupChecklistItem(
                title = "OpenAI API 키",
                status = if (keyRegistered) "키 등록됨" else "개인 키 필요",
                completed = keyRegistered,
                next = setup.nextStep == SetupStep.OPEN_AI_KEY
            ) {
                if (!keyRegistered) SetupGuidanceText("본인의 OpenAI API 프로젝트에서 발급한 키를 등록하세요.")
            }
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
            val modelNext = setup.nextStep == SetupStep.MODELS
            if (SetupStep.MODELS in visibleSteps) SetupChecklistItem(
                title = "${setup.totalSteps}. " +
                    if (setup.modelTask == CaptionTask.TRANSCRIBE) "음성 인식 모델" else "음성·번역 모델",
                status = setup.modelStatusLabel(),
                completed = setup.modelStage == ModelSetupStage.READY,
                next = modelNext,
                warning = setup.modelStage == ModelSetupStage.ERROR
            ) {
                if (setup.modelStage == ModelSetupStage.ERROR) {
                    Text("모델 준비 오류 · MOD-01", style = MaterialTheme.typography.labelMedium)
                    Text(setup.modelMessage?.takeIf { it.isNotBlank() }
                        ?: "모델 준비에 실패했습니다. 연결과 저장 공간을 확인해 주세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
                if (setup.modelStage == ModelSetupStage.CHECKING) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(requireNotNull(setup.modelStageGuidance()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (setup.modelStage != ModelSetupStage.READY &&
                    (setup.downloadedBytes > 0 || setup.canCancelModelPreparation) &&
                    (!setup.canCancelModelPreparation || modelNext)) {
                    ModelDownloadProgress(setup)
                }
                setup.activeModelFileLabel()?.let { name ->
                    Text("현재 파일: $name",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (setup.modelStage != ModelSetupStage.READY) {
                    setup.modelStorageNotice(deviceContext.noBackupFilesDir.usableSpace)?.let { notice ->
                        Text(notice.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (notice.insufficient) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (modelNext && setup.canPrepareModels) SetupGuidanceText(setup.modelPreparationGuidance())
                if (setup.modelStage != ModelSetupStage.CHECKING) {
                    setup.modelStageGuidance()?.let { SetupGuidanceText(it) }
                }
            }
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
        shape = RectangleShape,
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

@Composable
private fun ModelDownloadProgress(setup: MainSetupState) {
    Text(setup.modelProgressSummary(),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    setup.modelRemainingLabel()?.let {
        Text(it, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val progress = setup.downloadProgress
    if (progress != null) {
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth()
        )
        if (progress >= 1f && setup.modelStage != ModelSetupStage.READY) {
            Text("전송량이 100%여도 파일 검증이 끝나야 준비가 완료됩니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else if (setup.modelStage == ModelSetupStage.DOWNLOADING) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

