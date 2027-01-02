package com.charles.livecaptionn.comic

import android.app.Activity.RESULT_OK
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.charles.livecaptionn.LiveCaptionApp
import com.charles.livecaptionn.MainActivity
import com.charles.livecaptionn.R
import com.charles.livecaptionn.cloud.ComicUsage
import com.charles.livecaptionn.cloud.ComicUsageKind
import com.charles.livecaptionn.monetization.TimeWallet
import com.charles.livecaptionn.service.balanceLabel
import com.charles.livecaptionn.service.BalanceWarnings
import com.charles.livecaptionn.settings.RecognitionLanguages
import com.charles.livecaptionn.settings.TranslationDuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

internal enum class ComicStopReason {
    APP, TOOLBAR, NOTIFICATION, PROJECTION_STOPPED, SCREEN_OFF, RESIZED, TIMEOUT, SERVICE_DESTROYED, ERROR
}

internal data class ComicStop(val reason: ComicStopReason, val elapsedMs: Long = SystemClock.elapsedRealtime())

// "auto" is a local selection only. The translation API accepts concrete languages.
internal val comicSourceChoices = linkedMapOf(RecognitionLanguages.AUTO to "자동") + comicLanguages

internal data class ComicStatus(
    val active: Boolean = false,
    val source: String = RecognitionLanguages.AUTO,
    val duration: TranslationDuration = TranslationDuration.DEFAULT,
    val message: String = "",
    val stop: ComicStop? = null,
    val book: ComicBookOptions = ComicBookOptions(),
)

/** Ephemeral state. Never store a projection token or consent across sessions. */
internal object ComicSession {
    val status = MutableStateFlow(ComicStatus())
    val appVisible = MutableStateFlow(false)
    val active get() = status.value.active

    fun start(context: Context, source: String, duration: TranslationDuration, permission: Intent,
              book: ComicBookOptions) {
        if (active) return
        val selected = ComicStatus(active = true, source = source, duration = duration, book = book,
            message = "만화 앱으로 이동해 주세요.")
        status.value = selected
        try {
            ContextCompat.startForegroundService(context, Intent(context, ComicService::class.java)
                .putExtra("language", source).putExtra("projection", permission))
        } catch (_: RuntimeException) {
            status.value = selected.copy(active = false, book = ComicBookOptions(),
                message = "화면 공유를 시작하지 못했습니다. 다시 시도해 주세요.")
        }
    }

    fun stop(context: Context) {
        if (active && context.stopService(Intent(context, ComicService::class.java))) {
            status.value = status.value.copy(stop = ComicStop(ComicStopReason.APP))
        }
    }
}

/** Separate projection owner. No recording/audio permissions or persistent caption history. */
internal class ComicService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val app get() = (application as LiveCaptionApp).container
    private val notifications get() = checkNotNull(getSystemService(NotificationManager::class.java))
    private var projection: MediaProjection? = null
    private var virtual: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var layer: ComicOverlay? = null
    private var controls: ComicControls? = null
    private var time: ComicReadingTime? = null
    private var usage: ComicUsage? = null
    private val usageLock = Mutex()
    private val warnings = BalanceWarnings()
    private var requested = false
    private var releasePage: Job? = null
    private val pulseTick = Runnable { sendPulse() }
    private var busy = false
    private var limited = false
    private var failed = false
    private var pageNotice = ""
    private var authBlocked = false
    private var retryCapture = false
    private val visible get() = sourceVisible && !ComicSession.appVisible.value
    private var frames: ComicFrames? = null
    private var ocr: ComicOcr? = null
    private var ending = false
    private var registered = false
    private var sourceVisible = true
    private val screen = Point()
    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                end("화면이 꺼져 공유를 종료했습니다. 다시 시작해 주세요.", ComicStopReason.SCREEN_OFF)
            }
        }
    }

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = end("화면 공유가 중지됐습니다. 만화 앱을 다시 선택해 주세요.",
            ComicStopReason.PROJECTION_STOPPED)

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            sourceVisible = isVisible
            visibility()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            // A cropped / split window has no reliable absolute position in another app.
            if (width != screen.x || height != screen.y) {
                end("전체 화면으로 만화를 열고 다시 시작해 주세요.", ComicStopReason.RESIZED)
            }
        }
    }

    private fun visibility() {
        if (ending) return
        val display = virtual ?: return
        val clock = time ?: return
        clock.visible(visible, SystemClock.elapsedRealtime())
        sendPulse()
        if (ending) return
        if (!clock.reading) cancelRetryCapture()
        // A still reader may produce just one frame before our own activity stops.
        // Arm the consumer before attaching the surface so that frame cannot be drained
        // while hidden. Reattaching also requests a fresh page after switching apps.
        frames?.setVisible(clock.reading)
        if (ending) return
        try {
            if (!retryCapture) {
                val target = if (clock.reading) reader?.surface else null
                if (display.surface !== target) display.surface = target
            }
        } catch (_: RuntimeException) {
            end("화면을 읽지 못했습니다. 만화 앱을 다시 선택해 주세요.")
            return
        }
        renderControls()
        when {
            authBlocked -> status("번역 요청이 거부되었습니다. 공유를 종료한 뒤 다시 시도해 주세요.")
            clock.paused -> status("번역을 일시정지했습니다. 화면 공유는 유지됩니다.")
            visible -> status("스크롤을 멈추면 말풍선을 번역합니다.")
            frames?.isReadingHint(ComicSession.status.value.message) != true ->
                status("만화 앱으로 돌아가면 번역을 계속합니다.")
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (ending) return
            val clock = time ?: return
            val now = SystemClock.elapsedRealtime()
            val remaining = clock.remaining(now)
            if (remaining == 0L) {
                end("설정한 ${clock.duration.label}이 지나 화면 공유를 종료했습니다.", ComicStopReason.TIMEOUT)
                return
            }
            if (clock.pauseIfIdle(now)) {
                visibility()
                val message = "화면이 1분 동안 바뀌지 않아 번역을 일시정지했습니다."
                status(message)
                Toast.makeText(this@ComicService, message, Toast.LENGTH_LONG).show()
            }
            renderControls()
            if (!ending) handler.postDelayed(this, minOf(1_000L, remaining))
        }
    }

    private fun renderControls() {
        val clock = time ?: return
        if (ending) return
        try {
            if (!visible || retryCapture) {
                controls?.hide()
                return
            }
            val now = SystemClock.elapsedRealtime()
            val balance = usage?.takeIf { it.account.valid }?.let {
                TimeWallet.state.value.seconds?.let(::balanceLabel) ?: "잔액 확인 중"
            }
            controls?.render(ComicControlState(clock.used(now), clock.remaining(now), clock.paused,
                busy, limited, failed, authBlocked, pageNotice, balance))
        } catch (_: RuntimeException) {
            end("다른 앱 위에 표시 권한을 확인하고 다시 시작해 주세요.")
        }
    }

    private fun togglePause() {
        val clock = time ?: return
        if (ending || !visible || authBlocked) return
        clock.pause(!clock.paused, SystemClock.elapsedRealtime())
        visibility()
    }

    private fun pageFailed(value: Boolean) {
        failed = value
        time?.failed(value, SystemClock.elapsedRealtime())
        sendPulse()
        renderControls()
    }

    private fun sendPulse(blank: Boolean = false) {
        val session = usage ?: return
        if (ending) return
        val clock = time ?: return
        val now = SystemClock.elapsedRealtime()
        val active = clock.pulse(now, blank) ?: return
        handler.removeCallbacks(pulseTick)
        if (active) handler.postDelayed(pulseTick, 5_000L)
        val update = scope.launch {
            // Serialize pause/resume with the previous heartbeat and the final close.
            val ok = usageLock.withLock {
                if (active && !clock.ownsPulse(now)) return@launch
                !ending && session.account.valid && TimeWallet.usage("comic/pulse", session.id, active)
            }
            if (ending) return@launch
            val seconds = TimeWallet.state.value.seconds
            when {
                !session.account.valid -> end("로그인 계정이 변경되어 화면 공유를 종료했습니다.")
                seconds == 0L -> end("번역 시간을 모두 사용해 화면 공유를 종료했습니다.")
                !ok || seconds == null -> end("남은 시간을 확인하지 못해 화면 공유를 종료했습니다. 연결을 확인해 주세요.")
                active -> warnings.next(seconds)?.let {
                    Toast.makeText(this@ComicService, "남은 번역 시간이 ${it}분 이하입니다.", Toast.LENGTH_LONG).show()
                }
            }
        }
        if (!active) releasePage = update
    }

    private fun chooseRegion() {
        if (ending || retryCapture || !visible || time?.reading != true || busy || limited) return
        val input = reader ?: return
        val toolbar = controls ?: return
        try {
            // Disconnect before showing the picker. Never feed its border or prompt into OCR.
            retryCapture = true
            virtual?.surface = null
            // Cancel a pending supplemental read before the picker can receive its result.
            frames?.showOriginal(true)
            toolbar.selectRegion { box ->
                retryCapture = false
                if (ending || !visible || time?.reading != true) return@selectRegion
                val crop = box?.project(screen.x, screen.y, input.width, input.height)
                if (crop != null && minOf(crop.width, crop.height) >= 8) retry(crop)
                if (!retryCapture && !ending) {
                    frames?.showOriginal(false)
                    visibility()
                }
            }
        } catch (_: RuntimeException) {
            end("영역을 선택할 수 없습니다. 화면 공유를 다시 시작해 주세요.")
        }
    }

    // A freshly turned static page may emit only one frame, while the previous
    // translation was still visible. Ask the existing display for one clean frame
    // after hiding it. Never unmask the old capture or request new consent.
    private fun redrawPage() {
        if (ending || retryCapture || !visible || time?.reading != true) return
        val display = virtual ?: return
        scope.launch {
            try {
                display.surface = null
                delay(45)
                if (!ending && !retryCapture && visible && time?.reading == true && virtual === display) {
                    display.surface = reader?.surface
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                if (!ending) end("화면을 읽지 못했습니다. 만화 앱을 다시 선택해 주세요.")
            }
        }
    }

    // Reuse the consented display. Never request a second projection or reuse its token.
    private fun retry(region: ComicBox? = null) {
        if (ending || retryCapture || time?.reading != true || !visible) return
        if (frames?.retryCurrentPage(waitForSurface = true, region = region) != true || ending) return
        retryCapture = true
        controls?.hide()
        try {
            virtual?.surface = null
            handler.postDelayed(attachForRetry, 90L)
        } catch (_: RuntimeException) {
            end("화면을 읽지 못했습니다. 만화 앱을 다시 선택해 주세요.")
        }
    }

    private val attachForRetry = Runnable {
        if (!ending && retryCapture && visible && time?.reading == true) {
            try {
                if (frames?.resumeRetryCapture() == true) virtual?.surface = reader?.surface
                handler.postDelayed(restoreControls, ComicMotion.QUIET_MS + 120L)
            } catch (_: RuntimeException) {
                end("화면을 읽지 못했습니다. 만화 앱을 다시 선택해 주세요.")
            }
        }
    }

    private val restoreControls = Runnable {
        retryCapture = false
        renderControls()
    }

    private fun cancelRetryCapture() {
        controls?.cancelSelection()
        handler.removeCallbacks(attachForRetry)
        handler.removeCallbacks(restoreControls)
        retryCapture = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == STOP || ending) {
            end(reason = if (intent?.action == STOP) ComicStopReason.NOTIFICATION else ComicStopReason.SERVICE_DESTROYED)
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY
        try {
            notifications.createNotificationChannel(NotificationChannel(
                CHANNEL, "만화 번역", NotificationManager.IMPORTANCE_LOW
            ))
            startForeground(NOTIFICATION, notification("화면 공유를 준비하고 있습니다."),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val session = ComicSession.status.value
            val runtime = app.runtimeStore.state.value
            check(session.active && session.source in comicSourceChoices && session.source == intent.getStringExtra("language"))
            check(!runtime.running && !runtime.stopping && Settings.canDrawOverlays(this))
            if (!app.cloudCaptionClient.isAvailable) {
                end("번역 서버가 설정되지 않았습니다. 앱을 업데이트해 주세요.")
                return START_NOT_STICKY
            }
            check(getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true)
            val token = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("projection", Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>("projection")
            val manager = checkNotNull(getSystemService(MediaProjectionManager::class.java))
            val capture = checkNotNull(manager.getMediaProjection(RESULT_OK, checkNotNull(token)))
            projection = capture
            capture.registerCallback(callback, handler)
            ContextCompat.registerReceiver(this, stopReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
            begin(capture, session)
        } catch (_: Exception) {
            end("화면 공유와 다른 앱 위에 표시 권한을 확인하고 다시 시도해 주세요.")
        } catch (_: LinkageError) {
            end("이 기기에서는 문자 인식 엔진을 열 수 없습니다.")
        }
        return START_NOT_STICKY
    }

    private fun begin(capture: MediaProjection, session: ComicStatus) {
        val account = app.cloudCaptionClient.captureAccount()
        if (account != null) {
            if (!account.valid || (TimeWallet.state.value.seconds ?: 0L) <= 0L) {
                end("로그인과 남은 번역 시간을 확인해 주세요.")
                return
            }
            usage = ComicUsage(account, ComicUsageKind.COMIC)
        }
        time = ComicReadingTime(SystemClock.elapsedRealtime(), session.duration, metered = account != null)
        screenSize(screen)
        // Cap capture bandwidth on high-resolution phones without cropping the display.
        val scale = comicCaptureScale(screen.x, screen.y)
        val w = (screen.x * scale).roundToInt()
        val h = (screen.y * scale).roundToInt()
        val input = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 4)
        reader = input
        val overlay = ComicOverlay(this).also { layer = it }
        overlay.prepare()
        val toolbar = ComicControls(this, ::togglePause, { retry() }, { end(reason = ComicStopReason.TOOLBAR) },
            ::chooseRegion, { frames?.showOriginal(it) })
        controls = toolbar
        val recognizer = ComicOcr(session.source).also { ocr = it }
        val translator = ComicTranslation(session.source) { language, texts ->
            // A delayed pause must not release a fresh request for the same sharing session.
            releasePage?.join()
            time?.requested()
            requested = true
            app.cloudCaptionClient.translateComic(language, texts, usage)
        }
        frames = ComicFrames(scope, input, recognizer::read, translator, overlay, ::status, { end(it) },
            controlBounds = toolbar::bounds,
            onAuthBlocked = { message ->
                if (!authBlocked) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                authBlocked = true
                time?.pause(true, SystemClock.elapsedRealtime())
                visibility()
            },
            onBusyChanged = {
                busy = it
                if (it && !limited) pageFailed(false) else renderControls()
            },
            onRetryBlocked = {
                limited = it
                if (it) pageFailed(true) else renderControls()
            },
            readDetailed = recognizer::readDetailed,
            readRegion = recognizer::readRegion,
            readSupplement = recognizer::readSupplement,
            redrawPage = ::redrawPage,
            book = session.book,
            onPageFailed = { pageFailed(true) },
            onPageChanged = { time?.changed(SystemClock.elapsedRealtime()) },
            onNoTranslation = {
                time?.translated(SystemClock.elapsedRealtime(), false)
                sendPulse(blank = true)
            },
            onDialogue = { lines ->
                toolbar.setDialogue(lines)
                time?.dialogueChanged(SystemClock.elapsedRealtime(), lines.isNotEmpty(),
                    overlay.lastLayout.placed, ::sendPulse)
            },
            onNotice = {
                if (pageNotice != it) {
                    pageNotice = it
                    renderControls()
                }
            })
        virtual = checkNotNull(capture.createVirtualDisplay("Comic", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, handler))
        if (account != null) scope.launch {
            TimeWallet.state.collect {
                if (!account.valid) end("로그인 계정이 변경되어 화면 공유를 종료했습니다.")
            }
        }
        scope.launch { ComicSession.appVisible.collect { visibility() } }
        if (!ending) handler.post(tick)
    }

    private fun screenSize(size: Point) {
        if (Build.VERSION.SDK_INT >= 30) {
            val bounds = checkNotNull(getSystemService(WindowManager::class.java)).maximumWindowMetrics.bounds
            size.set(bounds.width(), bounds.height())
        } else {
            @Suppress("DEPRECATION")
            getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(size)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (projection != null && Point().also(::screenSize) != screen) {
            end("화면 크기가 바뀌었습니다. 만화 번역을 다시 시작해 주세요.", ComicStopReason.RESIZED)
        }
    }

    private fun status(message: String) {
        if (ending || ComicSession.status.value.message == message) return
        ComicSession.status.value = ComicSession.status.value.copy(message = message)
        // The lock screen never shows recognized text.
        if (notifications.areNotificationsEnabled()) {
            try { notifications.notify(NOTIFICATION, notification(message)) } catch (_: SecurityException) { }
        }
    }

    private fun notification(message: String): android.app.Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val home = PendingIntent.getActivity(this, 42, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 43, Intent(this, ComicService::class.java).setAction(STOP), flags)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_overlay_captions)
            .setContentTitle(if (time?.paused == true) "만화 번역 일시정지" else "만화 번역 중")
            .setContentText(message).setOngoing(true)
            .setOnlyAlertOnce(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(home).addAction(R.drawable.overlay_stop, "공유 종료", stop).build()
    }

    private fun end(message: String = "", reason: ComicStopReason = ComicStopReason.ERROR) {
        if (ending) return
        ending = true
        val stopped = ComicSession.status.value.stop ?: ComicStop(reason)
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        val session = usage
        if (requested && session != null) scope.launch(NonCancellable) {
            usageLock.withLock {
                if (session.account.valid) TimeWallet.usage("comic/end", session.id)
            }
        }
        frames?.close()
        runCatching { controls?.close() }
        runCatching { layer?.close() }
        runCatching { virtual?.release() }
        runCatching { reader?.close() }
        runCatching { ocr?.close() }
        projection?.let {
            it.unregisterCallback(callback)
            runCatching { it.stop() }
        }
        projection = null
        if (registered) unregisterReceiver(stopReceiver)
        val detail = if (stopped.reason == ComicStopReason.APP) "" else message
        ComicSession.status.value = ComicSession.status.value.copy(active = false, message = detail, stop = stopped,
            book = ComicBookOptions())
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        end("공유 서비스가 종료됐습니다. 만화 번역을 다시 시작해 주세요.", ComicStopReason.SERVICE_DESTROYED)
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "comic_reading"
        const val NOTIFICATION = 619
        const val STOP = "comic.stop"
    }
}
