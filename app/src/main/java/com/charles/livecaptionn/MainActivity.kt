package com.charles.livecaptionn

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.content.ComponentName
import android.content.res.Configuration
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModelProvider
import com.charles.livecaptionn.comic.ComicSession
import com.charles.livecaptionn.service.CaptionForegroundService
import com.charles.livecaptionn.service.MediaProjectionHolder
import com.charles.livecaptionn.service.preparedCaptionStart
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.speech.RecognitionStatus
import com.charles.livecaptionn.ui.AudioPermissionAction
import com.charles.livecaptionn.ui.audioPermissionAction
import com.charles.livecaptionn.ui.CaptionStartGate
import com.charles.livecaptionn.ui.onlineUnavailableMessage
import com.charles.livecaptionn.ui.OpenAiStartConsent
import com.charles.livecaptionn.ui.HistoryScreen
import com.charles.livecaptionn.ui.CaptionScreen
import com.charles.livecaptionn.ui.CaptionToolsScreen
import com.charles.livecaptionn.ui.SplitAppChoice
import com.charles.livecaptionn.ui.SplitAppPicker
import com.charles.livecaptionn.ui.SplitScreenHelp
import com.charles.livecaptionn.ui.canRequestAdjacentLaunch
import com.charles.livecaptionn.ui.loadSplitAppChoices
import com.charles.livecaptionn.monetization.SubscriptionController
import com.charles.livecaptionn.monetization.AdsConsentController
import com.charles.livecaptionn.ui.MainScreen
import com.charles.livecaptionn.ui.MainViewModel
import com.charles.livecaptionn.ui.MainViewModelFactory
import com.charles.livecaptionn.ui.l10n.UiStringsProvider
import com.charles.livecaptionn.ui.theme.CaptionFrameTheme
import androidx.compose.runtime.CompositionLocalProvider
import com.charles.livecaptionn.update.LocalPlayUpdates
import com.charles.livecaptionn.update.PlayUpdates
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var homeRequest by mutableStateOf(0)
    private var showHistory by mutableStateOf(false)
    private var showCaptions by mutableStateOf(false)
    private var reviewLastCaptions by mutableStateOf(false)
    private var showCaptionTools by mutableStateOf(false)
    private var showAppPicker by mutableStateOf(false)
    private var loadingApps by mutableStateOf(false)
    private var appChoices by mutableStateOf<List<SplitAppChoice>>(emptyList())
    private var appPickerError by mutableStateOf<String?>(null)
    private var showSplitHelp by mutableStateOf(false)
    private var splitHelpMessage by mutableStateOf<String?>(null)
    private var companionLaunchPending = false
    private var startGate = CaptionStartGate()
    private var startPending by mutableStateOf(false)
    private var pendingCaptionSettings: CaptionSettings? = null
    private var cloudConsentSettings by mutableStateOf<CaptionSettings?>(null)
    private var completedAudioPermissionRequest = false
    private var audioPermissionSettingsRequired by mutableStateOf(false)
    private var captionNotificationsEnabled by mutableStateOf(false)
    private lateinit var mainViewModel: MainViewModel
    private lateinit var subscriptionController: SubscriptionController
    private lateinit var adsConsent: AdsConsentController

    private fun syncStartPending() { startPending = startGate.busy }

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            completedAudioPermissionRequest = true
            getPreferences(MODE_PRIVATE).edit().putBoolean("audio_permission_requested", true).apply()
            refreshAudioPermissionAction()
            if (::mainViewModel.isInitialized) mainViewModel.refreshPermissionState()
            val resumeStart = startGate.audioPermissionResult(granted)
            syncStartPending()
            if (resumeStart) continueStartCaptioning()
            else {
                pendingCaptionSettings = null
                if (!granted) setError(if (audioPermissionSettingsRequired)
                    "음성 녹음 권한이 거부되었습니다. 앱 설정에서 마이크 권한을 허용해 주세요."
                    else "영상 음성과 마이크 인식 모두 음성 녹음 권한이 필요합니다.")
            }
        }

    private val captionNotificationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshCaptionNotifications()
        }

    private val mediaProjectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val granted = result.resultCode == Activity.RESULT_OK && result.data != null
            val requested = startGate.busy
            val start = startGate.projectionResult(granted)
            syncStartPending()
            if (start) {
                lifecycleScope.launch {
                    val settings = pendingCaptionSettings
                        ?: mainViewModel.settingsForCaptionStart()
                    if (!startGate.servicePending) return@launch
                    MediaProjectionHolder.set(result.resultCode, result.data!!.clone() as Intent)
                    startCaptionService(settings.copy(audioSource = AudioSource.SYSTEM))
                }
            } else {
                pendingCaptionSettings = null
                if (requested && !granted) setError("시스템 오디오 캡처 권한이 허용되지 않았습니다.")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val updates = PlayUpdates(this)
        lifecycle.addObserver(updates)
        completedAudioPermissionRequest = savedInstanceState?.getBoolean("audio_permission_requested") == true ||
            getPreferences(MODE_PRIVATE).getBoolean("audio_permission_requested", false)
        refreshAudioPermissionAction()
        refreshCaptionNotifications()
        homeRequest = savedInstanceState?.getInt("home_request") ?: 0
        showHistory = savedInstanceState?.getBoolean("show_history") ?: false
        showCaptions = savedInstanceState?.getBoolean("show_captions") ?: false
        reviewLastCaptions = savedInstanceState?.getBoolean("review_last_captions") ?: false
        showCaptionTools = savedInstanceState?.getBoolean("show_caption_tools") ?: false
        companionLaunchPending = savedInstanceState?.getBoolean("companion_launch_pending") ?: false
        startGate = CaptionStartGate(savedInstanceState?.getString("start_stage"))
        consumeOpenMainIntent(intent)
        syncStartPending()
        val app = application as LiveCaptionApp
        mainViewModel = ViewModelProvider(this, MainViewModelFactory(app.container, application))[MainViewModel::class.java]
        subscriptionController = SubscriptionController(applicationContext)
        adsConsent = AdsConsentController(applicationContext)
        subscriptionController.start()
        adsConsent.refresh(this)
        lifecycleScope.launch {
            app.container.runtimeStore.state.collect { runtime ->
                if (runtime.running || runtime.status == RecognitionStatus.ERROR) {
                    cancelCaptionStart()
                }
            }
        }
        setContent {
            val vm = mainViewModel
            val ui by vm.state.collectAsStateWithLifecycle()
            val subscription by subscriptionController.state.collectAsStateWithLifecycle()
            val consent by adsConsent.state.collectAsStateWithLifecycle()
            val captionStateHolder = rememberSaveableStateHolder()
            val useDarkTheme = ui.settings.appThemeMode.useDarkColors(isSystemInDarkTheme())
            SideEffect {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !useDarkTheme
                controller.isAppearanceLightNavigationBars = !useDarkTheme
                val barColor = if (useDarkTheme) android.graphics.Color.rgb(18, 20, 25)
                    else android.graphics.Color.rgb(245, 248, 248)
                window.statusBarColor = barColor
                window.navigationBarColor = barColor
            }
            UiStringsProvider {
                CaptionFrameTheme(darkTheme = useDarkTheme) {
                    CompositionLocalProvider(LocalPlayUpdates provides updates) {
                    Surface(color = MaterialTheme.colorScheme.background) {
                        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                            BackHandler(enabled = showHistory || showCaptions || showCaptionTools) {
                                when {
                                    showCaptionTools -> showCaptionTools = false
                                    showHistory -> showHistory = false
                                    else -> closeCaptions()
                                }
                            }
                            if (showCaptionTools) {
                                CaptionToolsScreen(
                                    glossaryRepository = app.container.glossary,
                                    profileRepository = app.container.captionProfiles,
                                    currentSettings = ui.settings,
                                    canChangeSettings = !startPending && !ui.runtime.running && !ui.runtime.stopping,
                                    onApplyProfile = { profile ->
                                        if (startGate.busy) false else vm.applyCaptionProfile(profile)
                                    },
                                    onBack = { showCaptionTools = false },
                                    modifier = Modifier.weight(1f)
                                )
                            } else if (showCaptions && !showHistory) {
                                captionStateHolder.SaveableStateProvider("captions") {
                                CaptionScreen(
                                    ui = ui,
                                    onPauseResume = { sendCaptionAction(CaptionForegroundService.ACTION_PAUSE_RESUME) },
                                    onStop = { stopCaptionService() },
                                    onSettings = ::closeCaptions,
                                    onChooseApp = { chooseCompanionApp() },
                                    onSplitHelp = { splitHelpMessage = null; showSplitHelp = true },
                                    onShowOriginalChange = vm::updateShowOriginal,
                                    onReadingFocusChange = vm::updateReadingFocusMode,
                                    onTextSizeChange = vm::updateTextSize,
                                    onDisplayModeChange = vm::updateCaptionDisplayMode,
                                    onStart = { startCaptioning() },
                                    onAcceptLanguage = { code -> sendCaptionAction(
                                        CaptionForegroundService.ACTION_ACCEPT_LANGUAGE, code) },
                                    onDismissLanguage = { sendCaptionAction(CaptionForegroundService.ACTION_DISMISS_LANGUAGE) },
                                    startPending = startPending,
                                    reviewOnly = reviewLastCaptions,
                                    onDismissError = {
                                        vm.dismissSessionError()
                                        closeCaptions()
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                }
                            } else if (showHistory) {
                                HistoryScreen(
                                    historyStore = app.container.transcriptHistory,
                                    historySavingEnabled = vm.historySavingEnabled,
                                    onHistorySavingChange = vm::updateSaveHistory,
                                    onBack = { showHistory = false },
                                    modifier = Modifier.weight(1f)
                                )
                            } else {
                                captionStateHolder.SaveableStateProvider("home") {
                                // Preserve nested pages on ordinary Back, reset them on an explicit home intent.
                                key(homeRequest) {
                                MainScreen(
                                    viewModel = vm,
                                    onRequestAudioPermission = { requestMicrophonePermission() },
                                    onOpenOverlaySettings = {
                                        if (!vm.openOverlayPermissionSettings(this@MainActivity)) {
                                            setError("자막 표시 권한 설정을 열 수 없습니다. 화면 배치에서 분할 화면을 선택해 주세요.")
                                        }
                                    },
                                    onStart = { startCaptioning() },
                                    onStop = { stopCaptionService() },
                                    onPauseResume = { sendCaptionAction(CaptionForegroundService.ACTION_PAUSE_RESUME) },
                                    onRepairPlay = {
                                        vm.repairPlay(this@MainActivity) { completed ->
                                            if (completed) vm.dismissSessionError()
                                            val notice = if (completed) "인증 절차가 끝났습니다. 자막을 다시 시작해 주세요."
                                                else "인증을 완료하지 못했습니다. Google Play 계정과 기기 상태를 확인해 주세요."
                                            android.widget.Toast.makeText(this@MainActivity, notice,
                                                android.widget.Toast.LENGTH_LONG).show()
                                        }
                                    },
                                    onHistory = { showHistory = true },
                                    onOpenCaptions = { openCaptions(reviewOnly = false) },
                                    onReviewCaptions = { openCaptions(reviewOnly = true) },
                                    onOpenCaptionTools = {
                                        showHistory = false
                                        showCaptions = false
                                        showCaptionTools = true
                                    },
                                    onRemoveOpenAiApiKey = vm::removeOpenAiApiKey,
                                    onCancelModelPreparation = vm::cancelModelPreparation,
                                    startPending = startPending,
                                    audioPermissionSettingsRequired = audioPermissionSettingsRequired,
                                    onEnableCaptionNotifications = if (captionNotificationsEnabled) null
                                        else ::enableCaptionNotifications,
                                    subscription = subscription,
                                    consent = consent,
                                    onMonthlySubscription = { subscriptionController.purchase(this@MainActivity, "monthly",
                                        ui.runtime.running || ui.runtime.stopping) },
                                    onYearlySubscription = { subscriptionController.purchase(this@MainActivity, "yearly",
                                        ui.runtime.running || ui.runtime.stopping) },
                                    onPrivacyOptions = { adsConsent.showPrivacyOptions(this@MainActivity) },
                                    onRestoreSubscription = subscriptionController::refresh,
                                    allowUpdate = {
                                        !startGate.busy && !companionLaunchPending &&
                                            !showHistory && !showCaptions && !showCaptionTools &&
                                            !showAppPicker && !showSplitHelp && cloudConsentSettings == null
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                }
                                }
                            }
                        }
                        if (showAppPicker) SplitAppPicker(
                            apps = appChoices,
                            loading = loadingApps,
                            error = appPickerError,
                            onSelect = ::launchCompanionApp,
                            onDismiss = { showAppPicker = false }
                        )
                        if (showSplitHelp) SplitScreenHelp(
                            message = splitHelpMessage,
                            onDismiss = { showSplitHelp = false }
                        )
                        cloudConsentSettings?.let { settings ->
                            OpenAiStartConsent(
                                source = settings.audioSource,
                                task = settings.task,
                                personalKey = startGate.personalKey,
                                onAccept = {
                                    if (startGate.acceptCloudConsent()) {
                                        cloudConsentSettings = null
                                        continueStartCaptioning()
                                    }
                                },
                                onDismiss = ::cancelCaptionStart
                            )
                        }
                    }
                    }
                }
            }
        }
        if (startGate.checking) continueStartCaptioning()
    }

    override fun onDestroy() {
        if (::subscriptionController.isInitialized) subscriptionController.close()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeOpenMainIntent(intent)
    }

    private fun consumeOpenMainIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_CAPTIONS, false) == true) {
            intent.removeExtra(EXTRA_OPEN_CAPTIONS)
            openCaptions(reviewOnly = false)
            showCaptionTools = false
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_MAIN, false) != true) return
        intent.removeExtra(EXTRA_OPEN_MAIN)
        homeRequest++
        showAppPicker = false
        showSplitHelp = false
        companionLaunchPending = false
        showHistory = false
        closeCaptions()
        showCaptionTools = false
        // Cancel the existing gate, retaining canceled pending permission results until delivered.
        cancelCaptionStart()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("home_request", homeRequest)
        outState.putBoolean("show_history", showHistory)
        outState.putBoolean("show_captions", showCaptions)
        outState.putBoolean("review_last_captions", reviewLastCaptions)
        outState.putBoolean("show_caption_tools", showCaptionTools)
        outState.putBoolean("companion_launch_pending", companionLaunchPending)
        outState.putString("start_stage", startGate.savedStage)
        outState.putBoolean("audio_permission_requested", completedAudioPermissionRequest)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        ComicSession.appVisible.value = true
    }

    override fun onStop() {
        ComicSession.appVisible.value = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (::subscriptionController.isInitialized) subscriptionController.refresh()
        if (::mainViewModel.isInitialized) mainViewModel.refreshCloudState()
        refreshAudioPermissionAction()
        refreshCaptionNotifications()
        if (companionLaunchPending) {
            companionLaunchPending = false
            if (!isInMultiWindowMode) {
                splitHelpMessage = "자동으로 화면이 나뉘지 않았다면 최근 앱에서 분할 화면을 선택해 주세요."
                showSplitHelp = true
            }
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (isInMultiWindowMode) {
            companionLaunchPending = false
            showSplitHelp = false
        }
    }

    private fun currentAudioPermissionAction(): AudioPermissionAction = audioPermissionAction(
        granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        completedRequest = completedAudioPermissionRequest,
        showRationale = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
    )

    private fun refreshAudioPermissionAction() {
        audioPermissionSettingsRequired = currentAudioPermissionAction() == AudioPermissionAction.OPEN_SETTINGS
    }

    private fun openCaptions(reviewOnly: Boolean) {
        reviewLastCaptions = reviewOnly
        showHistory = false
        showCaptions = true
    }

    private fun closeCaptions() {
        showCaptions = false
        reviewLastCaptions = false
    }

    private fun refreshCaptionNotifications() {
        captionNotificationsEnabled =
            NotificationManagerCompat.from(this).areNotificationsEnabled() && blockedCaptionChannel() == null
    }

    private fun blockedCaptionChannel(): String? {
        val notifications = getSystemService(NotificationManager::class.java) ?: return null
        return listOf(CaptionForegroundService.CHANNEL_ID, CaptionForegroundService.ERROR_CHANNEL_ID)
            .firstOrNull { notifications.getNotificationChannel(it)?.importance == NotificationManager.IMPORTANCE_NONE }
    }

    private fun enableCaptionNotifications() {
        refreshCaptionNotifications()
        if (captionNotificationsEnabled || startGate.busy) return
        val preferences = getPreferences(MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED &&
            (!preferences.getBoolean("caption_notifications_requested", false) ||
                shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
            preferences.edit().putBoolean("caption_notifications_requested", true).apply()
            captionNotificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val blockedChannel = blockedCaptionChannel()
                .takeIf { NotificationManagerCompat.from(this).areNotificationsEnabled() }
            val intent = if (blockedChannel != null) Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, blockedChannel)
            else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            try {
                startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                setError("알림 설정을 열 수 없습니다. Android 설정에서 앱 알림을 허용해 주세요.")
            } catch (_: SecurityException) {
                setError("알림 설정을 열 수 없습니다. Android 설정에서 앱 알림을 허용해 주세요.")
            }
        }
    }

    private fun requestMicrophonePermission(forStart: Boolean = false) {
        if (forStart && !startGate.checking || !forStart && startGate.busy) return
        refreshAudioPermissionAction()
        if (audioPermissionSettingsRequired) {
            // A settings return only refreshes permission state; starting always needs another tap.
            cancelCaptionStart()
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (_: RuntimeException) {
                setError("앱 설정을 열 수 없습니다. Android 설정에서 마이크 권한을 허용해 주세요.")
            }
            return
        }
        if (!startGate.requestAudioPermission(forStart)) return
        syncStartPending()
        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun startCaptioning() {
        val container = (application as LiveCaptionApp).container
        val runtime = container.runtimeStore.state.value
        if (ComicSession.active || mainViewModel.comicImages.running || runtime.running || runtime.stopping ||
            mainViewModel.state.value.openAiKeyBusy || !startGate.begin()) return
        container.runtimeStore.update(::preparedCaptionStart)
        syncStartPending()
        continueStartCaptioning()
    }

    private fun continueStartCaptioning() {
        val app = application as LiveCaptionApp
        lifecycleScope.launch {
            if (!startGate.checking) return@launch
            val settings = pendingCaptionSettings ?: mainViewModel.settingsForCaptionStart()
            if (!startGate.checking) return@launch
            if (settings.processingEngine == CaptionProcessingEngine.OPENAI) {
                val cloud = app.container.cloudCaptionClient
                if (!cloud.isAvailable) {
                    setError(onlineUnavailableMessage(cloud.usesPersonalKey))
                    return@launch
                }
                if (startGate.awaitCloudConsent(cloud.usesPersonalKey)) {
                    pendingCaptionSettings = settings
                    cloudConsentSettings = settings
                    return@launch
                }
            }
            pendingCaptionSettings = settings
            if (settings.captionPlacement != CaptionPlacement.SPLIT_SCREEN &&
                !Settings.canDrawOverlays(this@MainActivity)) {
                setError("다른 앱 위에 표시 권한을 먼저 허용해 주세요.")
                return@launch
            }
            if (!startGate.busy) return@launch
            val granted = ContextCompat.checkSelfPermission(
                this@MainActivity, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestMicrophonePermission(forStart = true)
                return@launch
            }
            if (!hasRequiredOfflineModels(settings)) {
                mainViewModel.refreshModelPreparationState()
                setError("선택한 자막 작업의 모델 다운로드를 먼저 완료해 주세요.")
                return@launch
            }
            if (!startGate.busy) return@launch
            when (settings.audioSource) {
                AudioSource.SYSTEM -> {
                    val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val capture = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                    } else {
                        manager.createScreenCaptureIntent()
                    }
                    startGate.awaitProjection()
                    syncStartPending()
                    mediaProjectionLauncher.launch(capture)
                }
                AudioSource.MIC -> startCaptionService(settings)
            }
        }
    }

    private fun setError(message: String) {
        cancelCaptionStart()
        (application as LiveCaptionApp).container.runtimeStore.update {
            it.copy(running = false, status = RecognitionStatus.ERROR, lastError = message)
        }
    }

    private fun hasRequiredOfflineModels(settings: CaptionSettings): Boolean {
        if (settings.processingEngine == CaptionProcessingEngine.OPENAI) return true
        val container = (application as LiveCaptionApp).container
        return container.translationModels.isReady(settings.sourceLanguageCode, settings.task)
    }

    private fun startCaptionService(settings: CaptionSettings) {
        val usesOpenAi = settings.processingEngine == CaptionProcessingEngine.OPENAI
        if (usesOpenAi) {
            val cloud = (application as LiveCaptionApp).container.cloudCaptionClient
            if (!cloud.isAvailable || !startGate.takeCloudConsent(cloud.usesPersonalKey)) {
                MediaProjectionHolder.clear()
                setError(if (!cloud.isAvailable) onlineUnavailableMessage(cloud.usesPersonalKey)
                    else "자막을 다시 시작하고 음성 전송에 동의해 주세요.")
                return
            }
        }
        // Permission results may arrive after files changed; never trust a stale READY screen.
        if (!hasRequiredOfflineModels(settings)) {
            MediaProjectionHolder.clear()
            mainViewModel.refreshModelPreparationState()
            setError("선택한 자막 작업의 모델 다운로드를 먼저 완료해 주세요.")
            return
        }
        startGate.serviceRequested()
        syncStartPending()
        val intent = Intent(this, CaptionForegroundService::class.java).apply {
            action = CaptionForegroundService.ACTION_START
            putExtra(CaptionForegroundService.EXTRA_AUDIO_SOURCE, settings.audioSource.name)
            putExtra(CaptionForegroundService.EXTRA_PROCESSING_ENGINE, settings.processingEngine.name)
            putExtra(CaptionForegroundService.EXTRA_CAPTION_TASK, settings.task.name)
            putExtra(CaptionForegroundService.EXTRA_DURATION_MINUTES, settings.duration.minutes)
            if (BuildConfig.DEBUG && !usesOpenAi) {
                val key = CaptionForegroundService.EXTRA_DEBUG_OFFLINE_TIMING
                val candidate = this@MainActivity.intent.getStringExtra(key)
                if (candidate == "SHORT_PAUSE" || candidate == "FEWER_PREVIEWS") {
                    putExtra(key, candidate)
                }
            }
            if (usesOpenAi) {
                putExtra(CaptionForegroundService.EXTRA_OPENAI_CONSENT, true)
                putExtra(CaptionForegroundService.EXTRA_PERSONAL_ROUTE, startGate.personalKey)
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
            else startService(intent)
            if (settings.captionPlacement == CaptionPlacement.SPLIT_SCREEN) {
                openCaptions(reviewOnly = false)
            }
        } catch (_: RuntimeException) {
            MediaProjectionHolder.clear()
            setError("자막 서비스를 시작할 수 없습니다. 앱을 화면에 연 뒤 다시 시도해 주세요.")
        }
    }

    private fun cancelCaptionStart() {
        pendingCaptionSettings = null
        cloudConsentSettings = null
        startGate.cancel()
        syncStartPending()
    }

    private fun stopCaptionService() {
        val servicePending = startGate.servicePending
        cancelCaptionStart()
        val runtime = (application as LiveCaptionApp).container.runtimeStore.state.value
        if (!servicePending && !runtime.running && !runtime.stopping) return
        startService(Intent(this, CaptionForegroundService::class.java).apply {
            action = CaptionForegroundService.ACTION_STOP
        })
    }

    private fun sendCaptionAction(action: String, languageCode: String? = null) {
        val runtime = (application as LiveCaptionApp).container.runtimeStore.state.value
        if (!runtime.running || runtime.stopping) return
        startService(Intent(this, CaptionForegroundService::class.java).apply {
            this.action = action
            languageCode?.let { putExtra(CaptionForegroundService.EXTRA_LANGUAGE_CODE, it) }
        })
    }

    private fun chooseCompanionApp() {
        if (!canRequestAdjacentLaunch(Build.VERSION.SDK_INT, isInMultiWindowMode)) {
            splitHelpMessage = "이 Android 버전에서는 최근 앱에서 먼저 분할 화면을 열어 주세요."
            showSplitHelp = true
            return
        }
        showAppPicker = true
        loadingApps = true
        appPickerError = null
        lifecycleScope.launch {
            try {
                appChoices = withContext(Dispatchers.IO) { loadSplitAppChoices(this@MainActivity) }
            } catch (_: RuntimeException) {
                appPickerError = "앱 목록을 불러오지 못했습니다. 최근 앱에서 직접 분할 화면을 열 수 있습니다."
            } finally {
                loadingApps = false
            }
        }
    }

    private fun launchCompanionApp(app: SplitAppChoice) {
        showAppPicker = false
        companionLaunchPending = true
        try {
            startActivity(Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = ComponentName(app.packageName, app.activityName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            })
        } catch (_: RuntimeException) {
            companionLaunchPending = false
            splitHelpMessage = "선택한 앱을 열지 못했습니다. 최근 앱에서 직접 분할 화면을 열어 주세요."
            showSplitHelp = true
        }
    }

    companion object {
        const val EXTRA_OPEN_MAIN = "com.charles.livecaptionn.OPEN_MAIN"
        const val EXTRA_OPEN_CAPTIONS = "com.charles.livecaptionn.OPEN_CAPTIONS"
    }

}

