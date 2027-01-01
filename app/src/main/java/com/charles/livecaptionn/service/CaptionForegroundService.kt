package com.charles.livecaptionn.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.charles.livecaptionn.LiveCaptionApp
import com.charles.livecaptionn.MainActivity
import com.charles.livecaptionn.R
import com.charles.livecaptionn.cloud.CloudCaptionTask
import com.charles.livecaptionn.cloud.TranslationAccount
import com.charles.livecaptionn.monetization.TimeWallet
import com.charles.livecaptionn.overlay.OverlayController
import com.charles.livecaptionn.overlay.BubbleOverlayController
import com.charles.livecaptionn.ui.l10n.KoreanUiStrings
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.settings.TranslationDuration
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.RecognitionLanguages
import com.charles.livecaptionn.speech.RecognitionStatus
import com.charles.livecaptionn.speech.SpeechEngine
import com.charles.livecaptionn.speech.StreamingSttEngine
import com.charles.livecaptionn.speech.CloudSpeechPipeline
import com.charles.livecaptionn.speech.CAPTION_RESPONSE_WAIT
import com.charles.livecaptionn.speech.PLAYBACK_HELP
import com.charles.livecaptionn.speech.PLAYBACK_WAITING_HINT
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class CaptionForegroundService : Service() {
    private var serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var app: LiveCaptionApp

    private val captionSessionActive = AtomicBoolean(false)

    /** Bumps when the overlay view is attached so combine() re-runs (was skipping while overlay was null). */
    private val overlayReady = MutableStateFlow(0)

    private var speechEngine: SpeechEngine? = null
    /** Owned here until an engine actually starts and takes responsibility for projection cleanup. */
    private var preparedMediaProjection: MediaProjection? = null
    private var overlayController: OverlayController? = null
    private var bubbleOverlayController: BubbleOverlayController? = null
    private val pauseController = CaptionPauseController()
    private val paused: Boolean get() = pauseController.paused
    @Volatile private var failureMessage: String? = null
    private val lineIdCounter = java.util.concurrent.atomic.AtomicLong(0)
    private var setupJob: Job? = null
    private var expiryJob: Job? = null
    private var balanceJob: Job? = null
    private var account: TranslationAccount? = null
    private var cleanupJob: Job? = null
    private var destroyed = false
    private var ownedSessionId: Long? = null
    private var startupAttemptSessionId: Long? = null
    @Volatile private var stopping = false
    private fun isCaptureLive() = !stopping && captionSessionActive.get()

    private var sessionPlacement = CaptionPlacement.POPUP
    private var currentAudioSource = AudioSource.SYSTEM

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Must happen here, not in startFlow(): if the process was killed while
        // the notification was still showing, Android can deliver ACTION_STOP
        // (from the notification's "Stop" action) as the very first intent to a
        // freshly-created service instance, going straight to stopFlow() without
        // ACTION_START ever running. Initializing here guarantees `app` is set
        // no matter which action arrives first.
        app = application as LiveCaptionApp
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            // System restarted our sticky service with a null intent
            // (e.g., after process death). We cannot proceed without an
            // action, so stop cleanly to avoid foreground crash.
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_START -> {
                // CRITICAL: call startForeground synchronously here, BEFORE
                // any conditional / async work. Android's 5-second deadline
                // after startForegroundService() is enforced strictly (and
                // tighter on slower devices like the Fire tablet, which was
                // crashing during cold-start DataStore reads). Any early-exit
                // path below must therefore use stopForeground + stopSelf
                // instead of raw stopSelf, which previously crashed the app.
                if (stopping || captionSessionActive.get()) return START_NOT_STICKY
                startupAttemptSessionId = app.container.runtimeStore.state.value.sessionId
                val audioSource = intent.getStringExtra(EXTRA_AUDIO_SOURCE)
                    ?.let { runCatching { AudioSource.valueOf(it) }.getOrNull() }
                    ?: AudioSource.SYSTEM
                currentAudioSource = audioSource
                if (enterForeground(audioSource)) startFlow(intent)
            }
            ACTION_STOP -> {
                if (captionSessionActive.get() || stopping) stopFlow()
                else {
                    // Repeated Stop must not erase a completed split session retained by the app.
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            ACTION_REVOKE_CLOUD_CONSENT -> {
                (speechEngine as? StreamingSttEngine)?.abortCloud()
                if (captionSessionActive.get()) stopFlow("OpenAI 음성 전송을 종료했습니다.")
            }
            ACTION_PAUSE_RESUME -> togglePause()
            ACTION_NOTIFICATION_PAUSE -> if (!paused) togglePause()
            ACTION_NOTIFICATION_RESUME -> if (paused) togglePause()
            ACTION_RECONNECT -> if (ownedSessionId == intent.getLongExtra(EXTRA_SESSION_ID, -1L)) {
                reconnectCaptions(intent.getLongExtra(EXTRA_RECONNECT_REVISION, -1L))
            }
            ACTION_CHECK_SOUND -> if (isCaptureLive() && !paused &&
                ownedSessionId == intent.getLongExtra(EXTRA_SESSION_ID, -1L) &&
                app.container.runtimeStore.state.value.captureHint == PLAYBACK_WAITING_HINT) {
                Toast.makeText(this, PLAYBACK_HELP, Toast.LENGTH_LONG).show()
            }
            ACTION_TOGGLE_MINIMIZE -> toggleMinimized()
            ACTION_ACCEPT_LANGUAGE -> intent.getStringExtra(EXTRA_LANGUAGE_CODE)?.let(::acceptLanguageSuggestion)
            ACTION_DISMISS_LANGUAGE -> {
                val code = intent.getStringExtra(EXTRA_LANGUAGE_CODE)
                    ?: app.container.runtimeStore.state.value.suggestedLanguageCode
                code?.let(::dismissLanguageSuggestion)
            }
        }
        // A stale pane/notification action may recreate the service after capture already ended.
        if (!captionSessionActive.get() && !stopping) stopSelf()
        return START_NOT_STICKY
    }

    private fun enterForeground(audioSource: AudioSource): Boolean {
        val wantsMicrophone = audioSource != AudioSource.SYSTEM
        val hasMicPermission = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        // Android throws a SecurityException from startForeground() itself if
        // FOREGROUND_SERVICE_TYPE_MICROPHONE is requested without RECORD_AUDIO
        // actually granted. MainActivity checks this before the initial launch,
        // but startFlow()'s audioSource-mismatch re-entry can call this again
        // mid-session — fail closed instead of crashing with the OS exception.
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            when {
                audioSource == AudioSource.SYSTEM -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                wantsMicrophone && hasMicPermission -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                else -> 0
            }
        } else {
            0
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, buildNotification(), type)
            } else {
                startForeground(NOTIF_ID, buildNotification())
            }
            if (wantsMicrophone && !hasMicPermission) {
                failAndStop("음성 녹음 권한을 허용한 뒤 다시 시작해 주세요.")
                false
            } else true
        } catch (t: Throwable) {
            Log.e("CaptionService", "Unable to enter foreground", t)
            failAndStop("자막 서비스를 시작하지 못했습니다. 권한을 확인한 뒤 다시 시도해 주세요.")
            false
        }
    }

    private fun startFlow(intent: Intent) {
        if (stopping || !captionSessionActive.compareAndSet(false, true)) return
        val requestedTask = intent.getStringExtra(EXTRA_CAPTION_TASK)
            ?.let { runCatching { CaptionTask.valueOf(it) }.getOrNull() }
        failureMessage = null
        app.container.runtimeStore.update {
            startedCaptionSession(it).copy(running = true, paused = paused, stopping = false,
                recognizing = false, translating = false, captureHint = null, infoMessage = null,
                suggestedLanguageCode = null, changingLanguageCode = null, restartLanguageCode = null,
                status = if (paused) RecognitionStatus.PAUSED else RecognitionStatus.PROCESSING,
                lastError = null, skippedTranslations = 0, skippedSpeechSegments = 0,
                playbackStage = PlaybackStage.PREPARING.takeIf { currentAudioSource == AudioSource.SYSTEM },
                captionTask = requestedTask ?: CaptionTask.TRANSLATE)
        }
        val sessionId = app.container.runtimeStore.state.value.sessionId
        ownedSessionId = sessionId
        val owner = app.container.cloudCaptionClient.captureAccount()
        account = owner
        val duration = TranslationDuration.fromMinutes(
            intent.getIntExtra(EXTRA_DURATION_MINUTES, TranslationDuration.DEFAULT.minutes))
        expiryJob = serviceScope.launch {
            duration.awaitExpiry(
                onMinutesRemaining = { minutes ->
                    app.container.runtimeStore.update {
                        if (it.sessionId == sessionId && !it.stopping) it.copy(remainingMinutes = minutes) else it
                    }
                },
                nowMs = SystemClock::elapsedRealtime
            )
            if (isCaptureLive() && ownedSessionId == sessionId) {
                stopFlow("설정한 ${duration.label}이 지나 자막을 종료했습니다.")
            }
        }
        getSystemService(NotificationManager::class.java)?.cancel(ERROR_NOTIFICATION_ID)
        observeNotificationUpdates(sessionId)
        setupJob = serviceScope.launch {
            val captionSessionId = app.container.runtimeStore.state.value.sessionId
            val settings = app.container.settingsRepository.settingsFlow.first()
            val task = requestedTask
            if (task == null || !intent.getBooleanExtra(EXTRA_OPENAI_CONSENT, false)) {
                failAndStop("OpenAI 음성 전송에 동의한 뒤 다시 시작해 주세요.")
                return@launch
            }
            val cloudClient = app.container.cloudCaptionClient
            if (!cloudClient.isAvailable) {
                failAndStop("번역 서버 주소가 설정되지 않았습니다. 앱 버전을 확인해 주세요.")
                return@launch
            }
            if (owner != null && (!owner.valid || (TimeWallet.state.value.seconds ?: 0L) <= 0L)) {
                failAndStop("로그인과 남은 번역 시간을 확인해 주세요.")
                return@launch
            }
            // Placement is owned by this capture session, independent of later settings emissions.
            sessionPlacement = settings.captionPlacement
            app.container.runtimeStore.update {
                it.copy(sessionPlacement = sessionPlacement, captionTask = task)
            }
            if (sessionPlacement != CaptionPlacement.SPLIT_SCREEN) {
                if (!Settings.canDrawOverlays(this@CaptionForegroundService)) {
                    Log.e("CaptionService", "Overlay permission missing.")
                    failAndStop("다른 앱 위에 표시 권한을 허용한 뒤 다시 시작해 주세요.")
                    return@launch
                }
                if (sessionPlacement == CaptionPlacement.POPUP) {
                    app.container.settingsRepository.update { it.forNewPopup() }
                }
            }
            observeCaptionUpdates()
            val sttLanguageCode = RecognitionLanguages.normalizeMode(settings.sourceLanguageCode)
            app.container.runtimeStore.update {
                it.copy(running = true, paused = paused,
                    status = if (paused) RecognitionStatus.PAUSED else RecognitionStatus.PROCESSING)
            }

            val mediaProjection = if (currentAudioSource == AudioSource.SYSTEM) {
                val mpManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val data = MediaProjectionHolder.data
                if (data == null) {
                    Log.e("CaptionService", "MediaProjection data missing.")
                    failAndStop("동영상 음성 캡처 권한이 없습니다. 번역 시작을 다시 눌러 주세요.")
                    return@launch
                }
                try {
                    mpManager.getMediaProjection(MediaProjectionHolder.resultCode, data)
                        ?: run {
                            failAndStop("시스템 오디오 캡처를 시작하지 못했습니다. 다시 시도해 주세요.")
                            return@launch
                        }
                } catch (_: SecurityException) {
                    failAndStop("오디오 캡처 권한이 만료되었습니다. 다시 시작해 주세요.")
                    return@launch
                }
            } else {
                null
            }
            preparedMediaProjection = mediaProjection

            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    if (!captionSessionActive.get()) return
                    serviceScope.launch(Dispatchers.Main.immediate) {
                        if (isCaptureLive() && ownedSessionId == captionSessionId &&
                            preparedMediaProjection === mediaProjection) {
                            failAndStop("Android에서 음성 캡처가 종료되었습니다. 다시 시작해 주세요.")
                        }
                    }
                }
            }, Handler(Looper.getMainLooper()))

            val errorSink: (String?) -> Unit = { msg ->
                app.container.runtimeStore.update {
                    if (it.sessionId == captionSessionId) withRuntimeError(it, msg) else it
                }
            }

            fun playbackStage(stage: PlaybackStage) {
                app.container.runtimeStore.update {
                    if (it.sessionId == captionSessionId && it.running && !it.stopping && !it.paused)
                        it.copy(playbackStage = stage) else it
                }
            }

            val cloud = CloudSpeechPipeline(
                createSession = { mode, language, callback ->
                    cloudClient.createSession(mode, language, owner, callback)
                },
                diagnostics = cloudClient.diagnostics,
                metered = owner != null,
                playback = currentAudioSource == AudioSource.SYSTEM,
                onFirstSound = { playbackStage(PlaybackStage.WAITING) },
                task = if (task == CaptionTask.TRANSLATE) CloudCaptionTask.TRANSLATE else CloudCaptionTask.TRANSCRIBE,
                language = if (task == CaptionTask.TRANSLATE) RecognitionLanguages.AUTO else sttLanguageCode,
                nextId = lineIdCounter::incrementAndGet,
                publish = { id, text, final ->
                    val onDrawn = cloudClient.diagnostics?.onTranslationDrawn
                    app.container.runtimeStore.update {
                        if (it.sessionId == captionSessionId) applyDirectCaption(it, id, text, final, onDrawn) else it
                    }
                },
                discardDrafts = {
                    app.container.runtimeStore.update {
                        if (it.sessionId == captionSessionId) retainCompletedCaptions(it) else it
                    }
                },
                onResponseStall = { delayed ->
                    app.container.runtimeStore.update {
                        when {
                            it.sessionId != captionSessionId || it.paused || it.stopping -> it
                            delayed -> it.copy(captureHint = CAPTION_RESPONSE_WAIT,
                                reconnectRevision = it.reconnectRevision + 1)
                            it.captureHint == CAPTION_RESPONSE_WAIT -> it.copy(captureHint = null)
                            else -> it
                        }
                    }
                },
                onResync = {
                    app.container.runtimeStore.update {
                        if (it.sessionId == captionSessionId) it.copy(
                            infoMessage = "최신 음성에 자막을 다시 맞추는 동안 일부 대사가 생략될 수 있습니다."
                        ) else it
                    }
                },
                onFailure = { message ->
                    serviceScope.launch {
                        if (captionSessionActive.get() && app.container.runtimeStore.state.value.sessionId == captionSessionId) {
                            failAndStop(message)
                        }
                    }
                }
            )

            val engine = StreamingSttEngine(
                context = this@CaptionForegroundService,
                audioSource = currentAudioSource,
                mediaProjection = mediaProjection,
                languageCode = sttLanguageCode,
                scope = serviceScope,
                onError = errorSink,
                onHint = { hint -> app.container.runtimeStore.update {
                    if (it.sessionId == captionSessionId && !it.stopping && !it.paused) it.copy(captureHint = hint) else it
                } },
                cloud = cloud,
                onPlaybackReady = { playbackStage(PlaybackStage.READY) },
                onSilentPause = if (owner == null) null else ({
                    if (isCaptureLive() && !paused && ownedSessionId == sessionId) {
                        togglePause()
                        usageNotice(SILENT_PAUSE_MESSAGE)
                    }
                })
            )
            speechEngine = engine
            observeEngineStatus(engine.status)
            pauseController.attach(engine)
            if (owner != null && isCaptureLive()) observeBalance(owner, cloud)

            if (!stopping && captionSessionActive.get()) {
                if (sessionPlacement == CaptionPlacement.POPUP) showOverlay()
                if (sessionPlacement == CaptionPlacement.BUBBLE) showBubble()
            }
        }
    }

    private fun usageNotice(message: String) {
        if (!isCaptureLive()) return
        app.container.runtimeStore.update {
            if (it.sessionId == ownedSessionId && !it.stopping) it.copy(infoMessage = message) else it
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun observeBalance(owner: TranslationAccount, cloud: CloudSpeechPipeline) {
        balanceJob = serviceScope.launch {
            launch {
                TimeWallet.state.collect { wallet ->
                    if (!isCaptureLive()) return@collect
                    if (!owner.valid) {
                        failAndStop("로그인 계정이 변경되어 자막을 종료했습니다.")
                        return@collect
                    }
                    app.container.runtimeStore.update {
                        if (it.sessionId == ownedSessionId && !it.stopping) it.copy(balanceSeconds = wallet.seconds)
                        else it
                    }
                }
            }
            fun currentLink() = if (isCaptureLive() && !paused) cloud.readyConnectionId else null
            val exhausted = pollVoiceBalance(
                connectionId = ::currentLink,
                remaining = { link ->
                    val refreshed = TimeWallet.refresh { owner.valid && link == currentLink() }
                    if (refreshed && owner.valid) TimeWallet.state.value.seconds else null
                },
                notify = { usageNotice("남은 번역 시간이 ${it}분 이하입니다.") },
                initial = TimeWallet.state.value.seconds,
            )
            if (isCaptureLive()) failAndStop(
                if (exhausted) "번역 시간을 모두 사용해 자막을 종료했습니다."
                else "남은 시간을 확인하지 못해 자막을 종료했습니다. 연결을 확인해 주세요."
            )
        }
    }

    private fun observeEngineStatus(statusFlow: StateFlow<RecognitionStatus>) {
        serviceScope.launch {
            statusFlow.collectLatest { status ->
                if (!stopping) {
                    app.container.runtimeStore.update {
                        it.copy(status = if (paused && status != RecognitionStatus.ERROR) RecognitionStatus.PAUSED else status)
                    }
                    if (status == RecognitionStatus.ERROR) {
                        failAndStop(app.container.runtimeStore.state.value.lastError
                            ?: "음성 인식을 시작하지 못했습니다. 권한과 네트워크 연결을 확인해 주세요.")
                    }
                }
            }
        }
    }

    /**
     * Keep live capture settings observed for every placement. When present, the popup
     * uses the same stream so rapid runtime/settings changes cannot render out of order.
     */
    private fun observeCaptionUpdates() {
        serviceScope.launch {
            combine(
                app.container.runtimeStore.state,
                app.container.settingsRepository.settingsFlow,
                overlayReady
            ) { runtime, settings, _ -> Pair(runtime, settings) }
                .collectLatest { (runtime, settings) ->
                    if (overlayController == null && bubbleOverlayController == null) return@collectLatest
                    val ui = buildOverlayUiState(runtime, settings)
                    overlayController?.update(ui)
                    bubbleOverlayController?.update(ui, settings)
                }
        }
    }

    private fun showOverlay() {
        if (sessionPlacement != CaptionPlacement.POPUP || overlayController != null ||
            stopping || !captionSessionActive.get()) return
        serviceScope.launch {
            val settings = app.container.settingsRepository.settingsFlow.first()
            if (stopping || !captionSessionActive.get() || sessionPlacement != CaptionPlacement.POPUP) return@launch
            try {
                overlayController = OverlayController(
                    context = this@CaptionForegroundService,
                    scope = serviceScope,
                    settingsRepository = app.container.settingsRepository,
                    onPauseResume = { togglePause() },
                    onClose = { stopFlow() },
                    onReconnect = ::reconnectCaptions,
                    onToggleMinimize = { toggleMinimized() },
                    onAcceptLanguageSuggestion = ::acceptLanguageSuggestion,
                    onDismissLanguageSuggestion = ::dismissLanguageSuggestion,
                    uiStrings = { KoreanUiStrings.values }
                ).apply {
                    show(settings.overlayX, settings.overlayY, settings.overlayWidthDp, settings.overlayHeightDp)
                }
            } catch (_: RuntimeException) {
                failAndStop("자막 창을 표시할 수 없습니다. 다른 앱 위에 표시 권한을 확인해 주세요.")
                return@launch
            }
            val runtime = app.container.runtimeStore.state.value
            overlayController?.update(buildOverlayUiState(runtime, settings))
            overlayReady.value = overlayReady.value + 1
        }
    }

    private fun showBubble() {
        if (sessionPlacement != CaptionPlacement.BUBBLE || bubbleOverlayController != null ||
            stopping || !captionSessionActive.get()) return
        serviceScope.launch {
            val settings = app.container.settingsRepository.settingsFlow.first()
            if (stopping || !captionSessionActive.get() || sessionPlacement != CaptionPlacement.BUBBLE) return@launch
            try {
                bubbleOverlayController = BubbleOverlayController(
                    sourceContext = this@CaptionForegroundService,
                    scope = serviceScope,
                    settingsRepository = app.container.settingsRepository,
                    onPauseResume = { togglePause() },
                    onReconnect = ::reconnectCaptions,
                    onStop = { stopFlow() }
                ).apply { show(settings) }
            } catch (_: RuntimeException) {
                failAndStop("버블 자막을 표시하지 못했습니다. 다른 앱 위에 표시 권한을 확인해 주세요.")
                return@launch
            }
            bubbleOverlayController?.update(buildOverlayUiState(app.container.runtimeStore.state.value, settings), settings)
            overlayReady.value += 1
        }
    }

    private fun reconnectCaptions(revision: Long) {
        val runtime = app.container.runtimeStore.state.value
        if (!isCaptureLive() || paused || !runtime.acceptsReconnect(ownedSessionId ?: return, revision)) return
        (speechEngine as? StreamingSttEngine)?.retryIfDelayed()
    }

    private fun togglePause() {
        if (!captionSessionActive.get() || stopping) return
        pauseController.toggle()
        val owner = account
        if (paused && pauseController.hasStarted && owner != null) {
            val generation = pauseController.generation
            serviceScope.launch {
                TimeWallet.refreshAfterAudio {
                    owner.valid && isCaptureLive() && paused && pauseController.generation == generation
                }
            }
        }
        app.container.runtimeStore.update {
            val current = if (paused) retainCompletedCaptions(it) else it
            current.copy(
                paused = paused,
                playbackStage = PlaybackStage.PREPARING.takeIf { !paused && currentAudioSource == AudioSource.SYSTEM },
                captureHint = null,
                infoMessage = current.infoMessage?.takeUnless { !paused && it == SILENT_PAUSE_MESSAGE },
                status = when {
                    paused -> RecognitionStatus.PAUSED
                    (speechEngine as? StreamingSttEngine)?.status?.value == RecognitionStatus.LISTENING ->
                        RecognitionStatus.LISTENING
                    else -> RecognitionStatus.PROCESSING
                }
            )
        }
    }

    private fun toggleMinimized() {
        if (sessionPlacement != CaptionPlacement.POPUP || !captionSessionActive.get() || stopping) return
        serviceScope.launch {
            app.container.settingsRepository.update { it.copy(overlayMinimized = !it.overlayMinimized) }
        }
    }

    private fun dismissLanguageSuggestion(code: String) {
        if (!captionSessionActive.get() || stopping) return
        app.container.runtimeStore.update {
            if (it.suggestedLanguageCode == code) it.copy(suggestedLanguageCode = null) else it
        }
    }

    private fun acceptLanguageSuggestion(code: String) {
        if (stopping || !captionSessionActive.get()) return
        val store = app.container.runtimeStore
        if (!store.claimLanguageSuggestion(code)) return
        serviceScope.launch {
            applyClaimedLanguageSuggestion(
                store = store,
                code = code,
                writeLanguage = { language ->
                    app.container.settingsRepository.update { it.copy(sourceLanguageCode = language) }
                },
                stopSession = { stopFlow() },
                openMain = {
                    // Split readers stay in their pane and use its explicit restart action.
                    if (sessionPlacement != CaptionPlacement.SPLIT_SCREEN) startActivity(Intent(this@CaptionForegroundService, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(MainActivity.EXTRA_OPEN_MAIN, true)
                    })
                },
                onNavigationFailure = { message ->
                    failureMessage = failureMessage ?: message
                    Toast.makeText(this@CaptionForegroundService, message, Toast.LENGTH_LONG).show()
                }
            )
        }
    }

    private fun stopFlow(completionMessage: String? = null) {
        finishSession(completionMessage = completionMessage)
    }

    private fun failAndStop(message: String) {
        finishSession(error = message)
    }

    private fun finishSession(error: String? = null, completionMessage: String? = null) {
        if (stopping) return
        stopping = true
        expiryJob?.cancel()
        expiryJob = null
        balanceJob?.cancel()
        balanceJob = null
        val engine = speechEngine as? StreamingSttEngine
        if (error == null) engine?.preventCloudInput() else engine?.abortCloud()
        val sessionId = ownedSessionId
        if (sessionId == null) {
            if (error != null) {
                app.container.runtimeStore.update { failedCaptionStartup(it, startupAttemptSessionId, error) }
                showTerminalNotification(error)
            }
            captionSessionActive.set(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        app.container.runtimeStore.update {
            if (it.sessionId == sessionId) stoppingCaptionSession(it, error) else it
        }
        if (error != null) failureMessage = error
        captionSessionActive.set(false)
        // Dismiss overlays immediately; the existing cleanup owner still drains the caption stream.
        overlayController?.hide()
        overlayController = null
        bubbleOverlayController?.hide()
        bubbleOverlayController = null
        overlayReady.value = 0
        beginCleanup(error, completionMessage)
    }

    /** One cleanup owner survives Service destruction until the last caption arrives. */
    private fun beginCleanup(error: String? = null, completionMessage: String? = null) {
        if (cleanupJob != null) return
        val sessionId = ownedSessionId
        cleanupJob = serviceScope.launch(NonCancellable) {
            val waitingMessage = "OpenAI에서 마지막 자막을 받고 있습니다."
            setupJob?.cancelAndJoin()
            setupJob = null
            finishSpeechInference(
                stopSpeech = { speechEngine?.stop() },
                onWaiting = {
                    app.container.runtimeStore.update {
                        if (it.sessionId == sessionId) it.copy(infoMessage = waitingMessage) else it
                    }
                },
                onFailure = {
                    failureMessage = failureMessage ?: "OpenAI에서 마지막 자막을 완료하지 못했습니다."
                }
            )
            app.container.runtimeStore.update {
                if (it.sessionId == sessionId && it.infoMessage == waitingMessage) it.copy(infoMessage = null) else it
            }
            speechEngine = null
            val owner = account
            if (owner != null && owner.valid) serviceScope.launch(NonCancellable) {
                TimeWallet.refreshAfterAudio {
                    owner.valid && app.container.runtimeStore.state.value.sessionId == sessionId
                }
            }
            releaseUnstartedProjection()
            overlayController?.hide()
            overlayController = null
            bubbleOverlayController?.hide()
            bubbleOverlayController = null
            overlayReady.value = 0
            MediaProjectionHolder.clear()
            app.container.runtimeStore.update {
                if (sessionId == null || it.sessionId != sessionId) it else completedCaptionSession(failureMessage ?: it.lastError, error, failureMessage == null, completionMessage,
                    skippedTranslations = it.skippedTranslations,
                    skippedSpeechSegments = it.skippedSpeechSegments,
                    restartLanguageCode = it.restartLanguageCode,
                    sessionPlacement = sessionPlacement, retainedLines = it.transcriptLines, sessionId = it.sessionId,
                    recognitionElapsedMs = it.recognitionElapsedMs, translationElapsedMs = it.translationElapsedMs,
                    recognitionLatency = it.recognitionLatency, translationLatency = it.translationLatency,
                    captionTask = it.captionTask)
            }
            if (!destroyed) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                val completed = app.container.runtimeStore.state.value
                if (completed.sessionId == sessionId) {
                    completed.lastError?.let(::showTerminalNotification)
                }
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        destroyed = true
        stopping = true
        (speechEngine as? StreamingSttEngine)?.abortCloud()
        captionSessionActive.set(false)
        app.container.runtimeStore.update { interruptedCaptionSession(it, ownedSessionId) }
        val interrupted = app.container.runtimeStore.state.value
        if (interrupted.running && interrupted.sessionId == ownedSessionId) {
            failureMessage = failureMessage ?: interrupted.lastError
        }
        overlayController?.hide()
        overlayController = null
        bubbleOverlayController?.hide()
        bubbleOverlayController = null
        beginCleanup()
        serviceScope.cancel()
        MediaProjectionHolder.clear()
        super.onDestroy()
    }

    private fun releaseUnstartedProjection() {
        val projection = preparedMediaProjection
        preparedMediaProjection = null
        // An engine that never started has no owning capture worker/finally block.
        if (!pauseController.hasStarted) {
            try { projection?.stop() } catch (_: RuntimeException) { }
        }
    }

    private fun observeNotificationUpdates(sessionId: Long) {
        serviceScope.launch {
            app.container.runtimeStore.state.map { runtime ->
                if (runtime.sessionId == sessionId && runtime.running) {
                    captionNotificationPresentation(runtime) to runtime.sessionPlacement
                } else null
            }.distinctUntilChanged().collect { update ->
                if (update != null && !destroyed) {
                    postNotification(NOTIF_ID, buildNotification(update.first, update.second))
                }
            }
        }
    }

    private fun buildNotification(
        presentation: CaptionNotificationPresentation = captionNotificationPresentation(
            app.container.runtimeStore.state.value.takeIf { it.sessionId == ownedSessionId } ?:
                CaptionRuntimeState()
        ),
        placement: CaptionPlacement? = if (ownedSessionId == null) null else sessionPlacement
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            val destination = if (placement == CaptionPlacement.SPLIT_SCREEN)
                MainActivity.EXTRA_OPEN_CAPTIONS else MainActivity.EXTRA_OPEN_MAIN
            putExtra(destination, true)
        }
        val pending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(presentation.message)
            .setSmallIcon(R.drawable.ic_overlay_captions)
            .setContentIntent(pending)
            .setOnlyAlertOnce(true)
            .setOngoing(true)

        presentation.pauseAction?.let { action ->
            val resume = action == CaptionNotificationPauseAction.RESUME
            val pauseIntent = PendingIntent.getService(
                this, 2,
                Intent(this, CaptionForegroundService::class.java).apply {
                    this.action = if (resume) ACTION_NOTIFICATION_RESUME else ACTION_NOTIFICATION_PAUSE
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val stopIntent = PendingIntent.getService(
                this, 3,
                Intent(this, CaptionForegroundService::class.java).apply { this.action = ACTION_STOP },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            if (resume) builder.addAction(R.drawable.ic_overlay_play, "재개", pauseIntent)
            else builder.addAction(R.drawable.ic_overlay_pause, "일시정지", pauseIntent)
            if (presentation.canReconnect) {
                val retry = PendingIntent.getService(
                    this, 5,
                    reconnectIntent(this, ownedSessionId ?: -1L, presentation.reconnectRevision),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT
                )
                builder.addAction(R.drawable.ic_overlay_captions, "다시 연결", retry)
            } else if (presentation.message == PLAYBACK_WAITING_HINT) {
                val help = PendingIntent.getService(this, 6,
                    Intent(this, CaptionForegroundService::class.java).apply {
                        this.action = ACTION_CHECK_SOUND
                        putExtra(EXTRA_SESSION_ID, ownedSessionId ?: -1L)
                    }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT)
                builder.addAction(android.R.drawable.ic_menu_help, "소리 확인", help)
            }
            builder.addAction(R.drawable.ic_overlay_close, "종료", stopIntent)
        }
        return builder.build()
    }

    private fun showTerminalNotification(message: String) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_MAIN, true)
        }
        val openApp = PendingIntent.getActivity(
            this, 4, openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, ERROR_CHANNEL_ID)
            .setContentTitle("OpenAI 자막이 종료되었습니다")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setSmallIcon(R.drawable.ic_overlay_captions)
            .setContentIntent(openApp)
            .addAction(R.drawable.ic_overlay_captions, "앱 열기", openApp)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setTimeoutAfter(ERROR_NOTIFICATION_DURATION_MS)
            .build()
        if (!postNotification(ERROR_NOTIFICATION_ID, notification)) {
            Toast.makeText(this, "OpenAI 자막이 종료됐습니다. 앱을 열어 이유를 확인해 주세요.", Toast.LENGTH_LONG).show()
        }
    }

    private fun postNotification(id: Int, notification: Notification): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) return false
        val manager = getSystemService(NotificationManager::class.java) ?: return false
        if (!manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(notification.channelId)?.importance == NotificationManager.IMPORTANCE_NONE) {
            return false
        }
        return try {
            manager.notify(id, notification)
            true
        } catch (_: SecurityException) {
            // Notification permission can change while the foreground session is running.
            false
        }
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val ongoing = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_desc)
        }
        val terminal = NotificationChannel(
            ERROR_CHANNEL_ID,
            "자막 오류",
            NotificationManager.IMPORTANCE_DEFAULT
        )
        manager.createNotificationChannels(listOf(ongoing, terminal))
    }

    companion object {
        private const val SILENT_PAUSE_MESSAGE = "10초 동안 소리가 없어 자막을 일시정지했습니다."
        const val ACTION_START = "caption.action.START"
        const val ACTION_STOP = "caption.action.STOP"
        const val ACTION_REVOKE_CLOUD_CONSENT = "caption.action.REVOKE_CLOUD_CONSENT"
        const val ACTION_PAUSE_RESUME = "caption.action.PAUSE_RESUME"
        const val ACTION_TOGGLE_MINIMIZE = "caption.action.TOGGLE_MINIMIZE"
        const val ACTION_ACCEPT_LANGUAGE = "caption.action.ACCEPT_LANGUAGE"
        const val ACTION_DISMISS_LANGUAGE = "caption.action.DISMISS_LANGUAGE"
        const val EXTRA_LANGUAGE_CODE = "caption.extra.LANGUAGE_CODE"
        const val EXTRA_AUDIO_SOURCE = "caption.extra.AUDIO_SOURCE"
        const val EXTRA_CAPTION_TASK = "caption.extra.TASK"
        const val EXTRA_DURATION_MINUTES = "caption.extra.DURATION_MINUTES"
        const val EXTRA_OPENAI_CONSENT = "caption.extra.OPENAI_CONSENT"

        private const val ACTION_NOTIFICATION_PAUSE = "caption.action.PAUSE"
        private const val ACTION_NOTIFICATION_RESUME = "caption.action.RESUME"
        internal fun reconnectIntent(context: Context, sessionId: Long, revision: Long): Intent =
            Intent(context, CaptionForegroundService::class.java).apply {
                action = ACTION_RECONNECT
                putExtra(EXTRA_SESSION_ID, sessionId)
                putExtra(EXTRA_RECONNECT_REVISION, revision)
            }

        private const val ACTION_CHECK_SOUND = "caption.action.CHECK_SOUND"
        private const val ACTION_RECONNECT = "caption.action.RECONNECT"
        private const val EXTRA_RECONNECT_REVISION = "caption.extra.RECONNECT_REVISION"
        private const val EXTRA_SESSION_ID = "caption.extra.SESSION_ID"
        internal const val CHANNEL_ID = "caption_channel"
        internal const val ERROR_CHANNEL_ID = "caption_errors"
        private const val NOTIF_ID = 2001
        private const val ERROR_NOTIFICATION_ID = 2002
        private const val ERROR_NOTIFICATION_DURATION_MS = 25_000L
    }
}
