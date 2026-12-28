package com.charles.livecaptionn.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
import com.charles.livecaptionn.speech.LanguageRecommendationTracker
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.charles.livecaptionn.LiveCaptionApp
import com.charles.livecaptionn.BuildConfig
import com.charles.livecaptionn.MainActivity
import com.charles.livecaptionn.R
import com.charles.livecaptionn.cloud.CloudCaptionTask
import com.charles.livecaptionn.data.applyGlossary
import com.charles.livecaptionn.overlay.OverlayController
import com.charles.livecaptionn.overlay.BubbleOverlayController
import com.charles.livecaptionn.ui.l10n.KoreanUiStrings
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.settings.TranslationDuration
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.RecognitionLanguages
import com.charles.livecaptionn.speech.RecognitionStatus
import com.charles.livecaptionn.speech.SpeechEngine
import com.charles.livecaptionn.speech.SpeechResult
import com.charles.livecaptionn.speech.StreamingSttEngine
import com.charles.livecaptionn.speech.CloudSpeechPipeline
import com.charles.livecaptionn.speech.CAPTION_RESPONSE_WAIT
import com.charles.livecaptionn.speech.OfflineSpeechTiming
import com.charles.livecaptionn.translation.TranslationTimeoutException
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
import kotlinx.coroutines.withContext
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
    private var translationQueue: CaptionTranslationQueue<CaptionTranslationRequest>? = null
    @Volatile private var correctionJob: Job? = null
    private var setupJob: Job? = null
    private var expiryJob: Job? = null
    private var cleanupJob: Job? = null
    private var destroyed = false
    private var ownedSessionId: Long? = null
    private var startupAttemptSessionId: Long? = null
    private var onlineStartRequested = false
    @Volatile private var stopping = false
    private fun isCaptureLive() = !stopping && captionSessionActive.get()
    private var translationReleased = false
    /** Read by capture callbacks; initialized before speech starts. */
    @Volatile private var stableCaptions = true

    private var sessionPlacement = CaptionPlacement.POPUP
    private var currentAudioSource = AudioSource.SYSTEM
    private var languageSamples: Channel<Pair<Long, ByteArray>>? = null
    private var languageDetectionJob: Job? = null
    private var languageTracker: LanguageRecommendationTracker? = null
    private val windowLanguages = CaptionWindowLanguages()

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
                onlineStartRequested = intent.getStringExtra(EXTRA_PROCESSING_ENGINE) == CaptionProcessingEngine.OPENAI.name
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
                if (onlineStartRequested) {
                    (speechEngine as? StreamingSttEngine)?.abortCloud()
                    if (captionSessionActive.get()) stopFlow("OpenAI 음성 전송을 종료했습니다.")
                }
            }
            ACTION_PAUSE_RESUME -> togglePause()
            ACTION_NOTIFICATION_PAUSE -> if (!paused) togglePause()
            ACTION_NOTIFICATION_RESUME -> if (paused) togglePause()
            ACTION_RECONNECT -> if (ownedSessionId == intent.getLongExtra(EXTRA_SESSION_ID, -1L)) reconnectCaptions()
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
        val requestedEngine = intent.getStringExtra(EXTRA_PROCESSING_ENGINE)
            ?.let { runCatching { CaptionProcessingEngine.valueOf(it) }.getOrNull() }
        val requestedTask = intent.getStringExtra(EXTRA_CAPTION_TASK)
            ?.let { runCatching { CaptionTask.valueOf(it) }.getOrNull() }
        translationReleased = false
        correctionJob?.cancel()
        correctionJob = null
        failureMessage = null
        windowLanguages.clear()
        app.container.runtimeStore.update {
            startedCaptionSession(it).copy(running = true, paused = paused, stopping = false,
                recognizing = false, translating = false, captureHint = null, infoMessage = null,
                suggestedLanguageCode = null, changingLanguageCode = null, restartLanguageCode = null,
                status = if (paused) RecognitionStatus.PAUSED else RecognitionStatus.PROCESSING,
                lastError = null, skippedTranslations = 0, skippedSpeechSegments = 0,
                processingEngine = requestedEngine ?: CaptionProcessingEngine.OFFLINE,
                captionTask = requestedTask ?: CaptionTask.TRANSLATE)
        }
        val sessionId = app.container.runtimeStore.state.value.sessionId
        ownedSessionId = sessionId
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
            val engineMode = requestedEngine ?: settings.processingEngine
            val task = requestedTask ?: settings.task
            val online = engineMode == CaptionProcessingEngine.OPENAI
            val translatesLocally = !online && task == CaptionTask.TRANSLATE
            if (online && (requestedEngine == null || requestedTask == null ||
                    !intent.getBooleanExtra(EXTRA_OPENAI_CONSENT, false))) {
                failAndStop("OpenAI 음성 전송에 동의한 뒤 다시 시작해 주세요.")
                return@launch
            }
            val cloudClient = app.container.cloudCaptionClient
            val personalKey = intent.getBooleanExtra(EXTRA_PERSONAL_ROUTE, false)
            if (online && (!intent.hasExtra(EXTRA_PERSONAL_ROUTE) || !cloudClient.accepts(personalKey))) {
                failAndStop("지금은 온라인 자막을 이용할 수 없습니다. 오프라인을 선택해 주세요.")
                return@launch
            }
            // Placement is owned by this capture session, independent of later settings emissions.
            sessionPlacement = settings.captionPlacement
            app.container.runtimeStore.update {
                it.copy(sessionPlacement = sessionPlacement, processingEngine = engineMode, captionTask = task)
            }
            if (sessionPlacement != CaptionPlacement.SPLIT_SCREEN) {
                if (!Settings.canDrawOverlays(this@CaptionForegroundService)) {
                    Log.e("CaptionService", "Overlay permission missing.")
                    failAndStop("다른 앱 위에 표시 권한을 허용한 뒤 다시 시작해 주세요.")
                    return@launch
                }
                if (sessionPlacement == CaptionPlacement.POPUP) {
                    // A new popup always begins with its caption body visible.
                    app.container.settingsRepository.update { it.copy(overlayMinimized = false) }
                }
            }
            stableCaptions = settings.stableCaptions
            observeCaptionUpdates()
            if (translatesLocally) app.container.historyRecordingGate.initialize()

            // If the activity sent the wrong audio source in the intent extra
            // (legacy intent, settings changed between launch and service start),
            // re-enter foreground with the correct service type.
            if (!online && settings.audioSource != currentAudioSource) {
                currentAudioSource = settings.audioSource
                if (!enterForeground(currentAudioSource)) return@launch
            }
            val sttLanguageCode = RecognitionLanguages.normalizeMode(settings.sourceLanguageCode)
            val autoDetect = sttLanguageCode == RecognitionLanguages.AUTO

            if (!online && !app.container.translationModels.isReady(sttLanguageCode, task)) {
                failAndStop(if (task == CaptionTask.TRANSCRIBE) "음성 인식 모델을 먼저 준비해 주세요."
                    else "음성 인식·번역 모델을 먼저 준비해 주세요.")
                return@launch
            }

            app.container.runtimeStore.update {
                it.copy(running = true, paused = paused,
                    status = if (paused) RecognitionStatus.PAUSED else RecognitionStatus.PROCESSING)
            }

            if (translatesLocally) {
                try {
                    app.container.translationRepository.prewarm(sttLanguageCode, "ko")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failAndStop("번역 모델을 불러오지 못했습니다. 저장 공간과 모델 준비 상태를 확인해 주세요.")
                    return@launch
                }
            }

            if (!online && !autoDetect) {
                val samples = Channel<Pair<Long, ByteArray>>(
                    capacity = 2,
                    onBufferOverflow = BufferOverflow.DROP_OLDEST
                )
                languageSamples = samples
                languageTracker = LanguageRecommendationTracker(sttLanguageCode)
                languageDetectionJob = serviceScope.launch(Dispatchers.Default) {
                    for ((generation, audio) in samples) {
                        if (!captionSessionActive.get()) break
                        if (!pauseController.accepts(generation)) continue
                        val detected = app.container.languageIdentifier.detect(audio)
                        if (!pauseController.accepts(generation)) continue
                        val suggestion = languageTracker?.observe(detected, generation)
                        if (suggestion != null && captionSessionActive.get()) {
                            app.container.runtimeStore.update {
                                if (!pauseController.accepts(generation) || it.stopping || it.changingLanguageCode != null) it
                                else it.copy(suggestedLanguageCode = suggestion)
                            }
                        }
                    }
                }
            }

            if (translatesLocally) startTranslationQueue(captionSessionId)

            val onSpeechResult: (SpeechResult) -> Unit = onSpeechResult@{ result ->
                if (app.container.runtimeStore.state.value.sessionId != captionSessionId) return@onSpeechResult
                val knownLanguage = if (autoDetect) windowLanguages[result.audioWindowId] else null
                val snapshot = resolveCaptionSpeech(
                    if (knownLanguage == null) result else result.copy(detectedLanguageCode = knownLanguage), sttLanguageCode
                )
                val transcript = snapshot.text
                if (transcript.isBlank() && !result.isFinal) return@onSpeechResult

                val candidateId = lineIdCounter.incrementAndGet()
                var effectiveLineId = candidateId
                app.container.runtimeStore.update {
                    if (it.sessionId != captionSessionId) it else applyTranscriptResult(it, transcript, result.isFinal, candidateId,
                        snapshot.sourceLanguageCode, snapshot.audioWindowId).also { recorded ->
                        effectiveLineId = recorded.transcriptLines.lastOrNull()?.id ?: candidateId
                    }
                }
                if (translatesLocally && app.container.runtimeStore.state.value.sessionId == captionSessionId)
                    queueTranslation(snapshot, effectiveLineId, result.isFinal, captionSessionId)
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
                        if (captionSessionActive.get()) {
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

            val cloud = if (!online) null else CloudSpeechPipeline(
                createSession = { mode, language, callback ->
                    cloudClient.createSession(mode, language, personalKey, callback)
                },
                diagnostics = cloudClient.diagnostics,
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
                            delayed -> it.copy(captureHint = CAPTION_RESPONSE_WAIT)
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
                translateOfflineVideo = translatesLocally && currentAudioSource == AudioSource.SYSTEM,
                mediaProjection = mediaProjection,
                languageCode = sttLanguageCode,
                isCaptureLive = ::isCaptureLive,
                offlineTiming = OfflineSpeechTiming.select(BuildConfig.DEBUG && !online,
                    intent.getStringExtra(EXTRA_DEBUG_OFFLINE_TIMING)),
                onSkippedAudio = {
                    app.container.runtimeStore.update {
                        if (it.sessionId == captionSessionId) recordSkippedSpeechSegment(it) else it
                    }
                },
                localSttClient = app.container.localQwenClient,
                scope = serviceScope,
                onResult = onSpeechResult,
                onError = errorSink,
                onHint = { hint -> app.container.runtimeStore.update {
                    if (it.sessionId == captionSessionId && !it.stopping && !it.paused) it.copy(captureHint = hint) else it
                } },
                onRecognitionProcessing = { busy ->
                    // A new first pass takes precedence over a speculative polish.
                    if (busy) correctionJob?.cancel()
                    app.container.runtimeStore.update {
                        if (it.sessionId == captionSessionId) it.copy(recognizing = busy) else it
                    }
                },
                onRecognitionLatency = { elapsedMs, queuedMs ->
                    app.container.runtimeStore.update {
                        if (it.sessionId == captionSessionId) it.recordRecognitionTiming(elapsedMs, queuedMs) else it
                    }
                },
                onLanguageIdentified = { windowId, detected ->
                    val source = windowLanguages.record(windowId, detected)
                    if (source != null) app.container.runtimeStore.update {
                        if (it.sessionId == captionSessionId) updateCaptionWindowLanguage(it, windowId, source) else it
                    }
                },
                onUtteranceAudio = if (autoDetect) null else { audio ->
                    if (!paused) languageSamples?.trySend(pauseController.generation to audio)
                    Unit
                },
                detectLanguage = if (autoDetect) app.container.languageIdentifier::detect else null,
                onRevisionConflict = {
                    app.container.runtimeStore.update {
                        if (it.sessionId != captionSessionId) it else recordSkippedSpeechSegment(it).copy(
                            infoMessage = "이미 확정한 문장과 인식 결과가 달라 남은 구간을 생략했습니다."
                        )
                    }
                },
                onRecognitionLimit = {
                    app.container.runtimeStore.update {
                        if (it.sessionId != captionSessionId) it else recordSkippedSpeechSegment(it).copy(
                            infoMessage = "인식 결과가 처리 길이 한도에 가까워 해당 구간을 생략했습니다."
                        )
                    }
                },
                cloud = cloud
            )
            speechEngine = engine
            observeEngineStatus(engine.status)
            pauseController.attach(engine)

            if (!stopping && captionSessionActive.get()) {
                if (sessionPlacement == CaptionPlacement.POPUP) showOverlay()
                if (sessionPlacement == CaptionPlacement.BUBBLE) showBubble()
            }
        }
    }

    private fun startTranslationQueue(captionSessionId: Long) {
        translationQueue = CaptionTranslationQueue(
                CoroutineScope(serviceScope.coroutineContext + Dispatchers.IO),
                isCaptureLive = ::isCaptureLive,
                onFinalDropped = { request ->
                    app.container.runtimeStore.update {
                        if (it.sessionId == captionSessionId && pauseController.accepts(request.captureGeneration))
                            recordDroppedTranslation(it, request.lineId) else it
                    }
                },
                translate = process@{ request ->
                    if (!pauseController.accepts(request.captureGeneration)) return@process
                    val queuedMs = (System.nanoTime() - request.submittedAtNanos).coerceAtLeast(0L) / 1_000_000
                    app.container.runtimeStore.update {
                        if (it.sessionId == captionSessionId) it.copy(translating = true) else it
                    }
                    try {
                        translateSnapshot(request, captionSessionId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (!pauseController.accepts(request.captureGeneration)) return@process
                        val message = "번역 기록 처리에 실패했습니다. 저장 공간을 확인해 주세요."
                        failureMessage = failureMessage ?: message
                        app.container.runtimeStore.update {
                            if (it.sessionId == captionSessionId) it.copy(lastError = message) else it
                        }
                    } finally {
                        val elapsedMs = ((System.nanoTime() - request.submittedAtNanos).coerceAtLeast(0L) / 1_000_000)
                        app.container.runtimeStore.update {
                            when {
                                it.sessionId != captionSessionId -> it
                                !pauseController.accepts(request.captureGeneration) -> it.copy(translating = false)
                                else -> it.recordTranslationTiming(elapsedMs, queuedMs).copy(translating = false)
                            }
                        }
                    }
                }
            )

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
                            ?: "음성 인식을 시작하지 못했습니다. 권한과 선택한 처리 방식을 확인해 주세요.")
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
                    stableCaptions = settings.stableCaptions
                    if (settings.readingFocusMode) correctionJob?.cancel()
                    if (overlayController == null && bubbleOverlayController == null) return@collectLatest
                    val ui = buildOverlayUiState(runtime, settings)
                    overlayController?.update(ui)
                    bubbleOverlayController?.update(ui, settings)
                }
        }
    }

    private fun queueTranslation(snapshot: CaptionSpeechSnapshot, lineId: Long, isFinal: Boolean, captionSessionId: Long) {
        if (app.container.runtimeStore.state.value.sessionId != captionSessionId) return
        if (snapshot.text.isBlank()) return
        // Speech always takes priority over a speculative second pass.
        correctionJob?.cancel()
        if (!shouldTranslateCaption(isFinal, stableCaptions)) return
        val generation = pauseController.generation
        if (!pauseController.accepts(generation)) return
        val request = snapshot.request(lineId, isFinal, app.container.historyRecordingGate.captureConsent())
            .copy(captureGeneration = generation)
        val accepted = if (isFinal) translationQueue?.submitFinal(request) == true
            else translationQueue?.submitPartial(request) == true
        if (!accepted && isFinal) {
            failureMessage = failureMessage ?: REJECTED_TRANSLATION_MESSAGE
            app.container.runtimeStore.update {
                if (it.sessionId == captionSessionId) recordRejectedTranslation(it, lineId) else it
            }
        }
    }

    private suspend fun translateSnapshot(queuedRequest: CaptionTranslationRequest, captionSessionId: Long) {
        if (app.container.runtimeStore.state.value.sessionId != captionSessionId) return
        val captionSettings = app.container.settingsRepository.settingsFlow.first()
        if (!pauseController.accepts(queuedRequest.captureGeneration)) return
        // A pending preview may have been queued before the user enabled stability.
        if (!shouldTranslateCaption(queuedRequest.isFinal, captionSettings.stableCaptions)) return
        val request = queuedRequest.withDetectedWindowLanguage(windowLanguages[queuedRequest.audioWindowId])
        val translated = try {
            pauseController.translateIfCurrent(request.captureGeneration) {
                translateCaptionRequest(request, app.container.translationRepository)
            } ?: return
        } catch (_: TranslationTimeoutException) {
            if (!pauseController.accepts(request.captureGeneration)) return
            val message = "번역 시간이 초과되어 일부 문장을 번역하거나 저장하지 못했습니다."
            if (request.isFinal) failureMessage = failureMessage ?: message
            app.container.runtimeStore.update {
                if (it.sessionId == captionSessionId) it.copy(lastError = message) else it
            }
            return
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (!pauseController.accepts(request.captureGeneration)) return
            val message = "일부 문장을 번역하거나 저장하지 못했습니다. 번역 모델을 확인해 주세요."
            if (request.isFinal) failureMessage = failureMessage ?: message
            app.container.runtimeStore.update {
                if (it.sessionId == captionSessionId) it.copy(lastError = message) else it
            }
            return
        }
        if (translated.isBlank() || !pauseController.accepts(request.captureGeneration)) return
        val translatedWithGlossary = applyGlossary(translated, app.container.glossary.list())
        app.container.runtimeStore.update {
            if (it.sessionId != captionSessionId || !pauseController.accepts(request.captureGeneration)) it
            else applyTranscriptTranslation(
                runtime = it,
                lineId = request.lineId,
                translatedText = translatedWithGlossary,
                isFinalTranslation = request.isFinal
            )
        }
        if (request.isFinal && pauseController.accepts(request.captureGeneration) &&
            app.container.runtimeStore.state.value.sessionId == captionSessionId) {
            val historyEntry = captionHistoryEntry(
                request.withDetectedWindowLanguage(windowLanguages[request.audioWindowId]), translatedWithGlossary)
            val saved = app.container.historyRecordingGate.recordIfAllowed(request.historyConsent) {
                app.container.transcriptHistory.add(historyEntry)
            }
            val currentCorrectionSettings = app.container.settingsRepository.settingsFlow.first()
            if (shouldRefineCaptionDuringReading(currentCorrectionSettings) && captionSessionActive.get() &&
                !stopping && pauseController.accepts(request.captureGeneration)) {
                scheduleCaptionCorrection(
                    captionSessionId = captionSessionId,
                    captureGeneration = request.captureGeneration,
                    lineId = request.lineId,
                    firstTranslation = translatedWithGlossary,
                    historyEntryId = if (saved) historyEntry.id else null,
                    consent = request.historyConsent,
                    highlightEnabled = currentCorrectionSettings.correctionHighlightEnabled,
                    durationMs = currentCorrectionSettings.correctionHighlightDurationMs
                )
            }
        }
    }

    private fun scheduleCaptionCorrection(
        captionSessionId: Long,
        captureGeneration: Long,
        lineId: Long,
        firstTranslation: String,
        historyEntryId: String?,
        consent: com.charles.livecaptionn.data.HistoryRecordingGate.Consent?,
        highlightEnabled: Boolean,
        durationMs: Int
    ) {
        correctionJob?.cancel()
        correctionJob = serviceScope.launch(Dispatchers.IO) {
            // Wait for immediate speech work. A newer partial/final cancels this task.
            delay(650)
            if (!shouldRefineCaptionDuringReading(app.container.settingsRepository.settingsFlow.first())) return@launch
            val before = app.container.runtimeStore.state.value
            val target = before.transcriptLines.lastOrNull()?.takeIf { it.id == lineId }
            if (!captionSessionActive.get() || !pauseController.accepts(captureGeneration) ||
                before.sessionId != captionSessionId ||
                !before.running || before.stopping || before.paused || before.recognizing || before.translating ||
                translationQueue?.pendingFinalCount != 0 ||
                target?.translatedText != firstTranslation || !target.finalTranslationCommitted) return@launch
            val polished = try {
                withTimeoutOrNull(9_000) {
                    app.container.translationRepository.refineKoreanSubtitle(firstTranslation)
                } ?: return@launch
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@launch // A failed second pass must never hide the first translation.
            }
            val revised = try {
                applyGlossary(polished, app.container.glossary.list())
            } catch (_: Exception) { return@launch }
            if (!acceptableCaptionCorrection(firstTranslation, revised)) return@launch
            val currentSettings = app.container.settingsRepository.settingsFlow.first()
            if (!shouldRefineCaptionDuringReading(currentSettings)) return@launch
            val ms = com.charles.livecaptionn.settings.CorrectionHighlightPalette.normalizeDuration(durationMs)
            val until = if (highlightEnabled && currentSettings.correctionHighlightEnabled)
                SystemClock.elapsedRealtime() + ms else 0L
            app.container.runtimeStore.update {
                if (!captionSessionActive.get() || !pauseController.accepts(captureGeneration)) it
                else applyCaptionCorrection(
                    runtime = it,
                    sessionId = captionSessionId,
                    lineId = lineId,
                    firstTranslation = firstTranslation,
                    revised = revised,
                    untilElapsedMs = until,
                    highlight = highlightEnabled && currentSettings.correctionHighlightEnabled
                )
            }
            val accepted = app.container.runtimeStore.state.value.transcriptLines.any {
                it.id == lineId && it.translatedText == revised.trim() &&
                    it.finalTranslationCommitted
            }
            if (!accepted) return@launch
            if (until > 0L) {
                // Schedule removal before disk I/O. Slow history writes cannot extend the tint.
                serviceScope.launch {
                    delay(ms.toLong())
                    app.container.runtimeStore.update {
                        expireCaptionCorrection(it, captionSessionId, lineId, until)
                    }
                }
            }
            // Keep persisted text consistent with the revised caption if this consent interval is still valid.
            if (historyEntryId != null) {
                try {
                    app.container.historyRecordingGate.recordIfAllowed(consent) {
                        app.container.transcriptHistory.updateTranslatedTextById(
                            historyEntryId, firstTranslation, revised.trim())
                    }
                } catch (_: Exception) { /* The on-screen corrected text remains usable. */ }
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

    private fun reconnectCaptions() {
        val runtime = app.container.runtimeStore.state.value
        if (!isCaptureLive() || paused || ownedSessionId != runtime.sessionId || !runtime.canReconnect) return
        (speechEngine as? StreamingSttEngine)?.retryIfDelayed()
    }

    private fun togglePause() {
        if (!captionSessionActive.get() || stopping) return
        pauseController.toggle()
        if (paused) correctionJob?.cancel()
        app.container.runtimeStore.update {
            val current = if (paused) retainCompletedCaptions(it) else it
            current.copy(
                paused = paused,
                captureHint = null,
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
        languageTracker?.dismiss(code)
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
        val engine = speechEngine as? StreamingSttEngine
        if (error == null) engine?.preventCloudInput() else engine?.abortCloud()
        correctionJob?.cancel()
        correctionJob = null
        val sessionId = ownedSessionId
        if (sessionId == null) {
            if (error != null) {
                app.container.runtimeStore.update { failedCaptionStartup(it, startupAttemptSessionId, error) }
                if (onlineStartRequested) showTerminalNotification(error)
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
        // Dismiss overlays immediately; the existing cleanup owner still drains native work safely.
        overlayController?.hide()
        overlayController = null
        bubbleOverlayController?.hide()
        bubbleOverlayController = null
        overlayReady.value = 0
        beginCleanup(error, completionMessage)
    }

    /** One cleanup owner survives Service destruction until blocking native work has returned. */
    private fun beginCleanup(error: String? = null, completionMessage: String? = null) {
        if (cleanupJob != null) return
        val sessionId = ownedSessionId
        cleanupJob = serviceScope.launch(NonCancellable) {
            val waitingMessage = if (onlineStartRequested) "OpenAI에서 마지막 자막을 받고 있습니다."
                else NATIVE_STOP_WAIT_MESSAGE
            setupJob?.cancelAndJoin()
            setupJob = null
            languageSamples?.close()
            languageSamples = null
            finishSpeechInference(
                stopSpeech = { speechEngine?.stop() },
                joinLanguageDetection = {
                    languageDetectionJob?.join()
                    languageDetectionJob = null
                    languageTracker = null
                },
                releaseLanguageIdentifier = {
                    val runtime = app.container.runtimeStore.state.value
                    if (sessionId != null && runtime.sessionId == sessionId &&
                        runtime.processingEngine == CaptionProcessingEngine.OFFLINE) {
                        withContext(Dispatchers.Default) { app.container.languageIdentifier.close() }
                    }
                },
                onWaiting = {
                    app.container.runtimeStore.update {
                        if (it.sessionId == sessionId) it.copy(infoMessage = waitingMessage) else it
                    }
                },
                onFailure = {
                    failureMessage = failureMessage ?: if (onlineStartRequested)
                        "OpenAI에서 마지막 자막을 완료하지 못했습니다." else "음성 인식 종료 중 오류가 발생했습니다."
                }
            )
            app.container.runtimeStore.update {
                if (it.sessionId == sessionId && it.infoMessage == waitingMessage) it.copy(infoMessage = null) else it
            }
            speechEngine = null
            releaseUnstartedProjection()
            if (destroyed) translationQueue?.cancel()
            val drained = translationQueue?.finish() ?: true
            translationQueue = null
            val runtime = app.container.runtimeStore.state.value
            if (sessionId != null && runtime.sessionId == sessionId &&
                runtime.processingEngine == CaptionProcessingEngine.OFFLINE && runtime.captionTask == CaptionTask.TRANSLATE) {
                releaseTranslation()
            }
            windowLanguages.clear()
            overlayController?.hide()
            overlayController = null
            bubbleOverlayController?.hide()
            bubbleOverlayController = null
            overlayReady.value = 0
            MediaProjectionHolder.clear()
            app.container.runtimeStore.update {
                if (sessionId == null || it.sessionId != sessionId) it else completedCaptionSession(failureMessage ?: it.lastError, error, drained, completionMessage,
                    skippedTranslations = it.skippedTranslations,
                    skippedSpeechSegments = it.skippedSpeechSegments,
                    restartLanguageCode = it.restartLanguageCode,
                    sessionPlacement = sessionPlacement, retainedLines = it.transcriptLines, sessionId = it.sessionId,
                    recognitionElapsedMs = it.recognitionElapsedMs, translationElapsedMs = it.translationElapsedMs,
                    recognitionLatency = it.recognitionLatency, translationLatency = it.translationLatency,
                    processingEngine = it.processingEngine, captionTask = it.captionTask)
            }
            if (!destroyed) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                val completed = app.container.runtimeStore.state.value
                if (onlineStartRequested && completed.sessionId == sessionId) {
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
        languageSamples?.close()
        languageSamples = null
        translationQueue?.cancel()
        correctionJob?.cancel()
        correctionJob = null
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

    private fun releaseTranslation() {
        if (translationReleased) return
        translationReleased = true
        app.container.translationRepository.close()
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
                CaptionRuntimeState(processingEngine = if (onlineStartRequested)
                    CaptionProcessingEngine.OPENAI else CaptionProcessingEngine.OFFLINE)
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
                    Intent(this, CaptionForegroundService::class.java).apply {
                        this.action = ACTION_RECONNECT
                        putExtra(EXTRA_SESSION_ID, ownedSessionId ?: -1L)
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(R.drawable.ic_overlay_captions, "다시 연결", retry)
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
        const val ACTION_START = "caption.action.START"
        const val ACTION_STOP = "caption.action.STOP"
        const val ACTION_REVOKE_CLOUD_CONSENT = "caption.action.REVOKE_CLOUD_CONSENT"
        const val ACTION_PAUSE_RESUME = "caption.action.PAUSE_RESUME"
        const val ACTION_TOGGLE_MINIMIZE = "caption.action.TOGGLE_MINIMIZE"
        const val ACTION_ACCEPT_LANGUAGE = "caption.action.ACCEPT_LANGUAGE"
        const val ACTION_DISMISS_LANGUAGE = "caption.action.DISMISS_LANGUAGE"
        const val EXTRA_LANGUAGE_CODE = "caption.extra.LANGUAGE_CODE"
        const val EXTRA_AUDIO_SOURCE = "caption.extra.AUDIO_SOURCE"
        const val EXTRA_PROCESSING_ENGINE = "caption.extra.PROCESSING_ENGINE"
        internal const val EXTRA_DEBUG_OFFLINE_TIMING = "caption.extra.DEBUG_OFFLINE_TIMING"
        const val EXTRA_CAPTION_TASK = "caption.extra.TASK"
        const val EXTRA_DURATION_MINUTES = "caption.extra.DURATION_MINUTES"
        const val EXTRA_OPENAI_CONSENT = "caption.extra.OPENAI_CONSENT"
        const val EXTRA_PERSONAL_ROUTE = "caption.extra.PERSONAL_ROUTE"

        private const val ACTION_NOTIFICATION_PAUSE = "caption.action.PAUSE"
        private const val ACTION_NOTIFICATION_RESUME = "caption.action.RESUME"
        private const val ACTION_RECONNECT = "caption.action.RECONNECT"
        private const val EXTRA_SESSION_ID = "caption.extra.SESSION_ID"
        internal const val CHANNEL_ID = "caption_channel"
        internal const val ERROR_CHANNEL_ID = "caption_errors"
        private const val NOTIF_ID = 2001
        private const val ERROR_NOTIFICATION_ID = 2002
        private const val ERROR_NOTIFICATION_DURATION_MS = 25_000L
        private const val NATIVE_STOP_WAIT_MESSAGE =
            "음성 입력을 중단하고 남은 자막을 처리 중입니다. 계속 멈춰 있으면 Android 앱 설정에서 강제 종료한 뒤 다시 열 수 있습니다."
                    }
}

