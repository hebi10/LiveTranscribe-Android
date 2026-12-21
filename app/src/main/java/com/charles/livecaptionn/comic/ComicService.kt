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
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.charles.livecaptionn.LiveCaptionApp
import com.charles.livecaptionn.MainActivity
import com.charles.livecaptionn.R
import com.charles.livecaptionn.models.OfflineModelPack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal data class ComicStatus(
    val active: Boolean = false,
    val source: String = "ja",
    val online: Boolean = false,
    val message: String = "",
)

/** Ephemeral state. Never store a projection token or consent across sessions. */
internal object ComicSession {
    val status = MutableStateFlow(ComicStatus())
    val appVisible = MutableStateFlow(false)
    val active get() = status.value.active

    fun start(context: Context, source: String, online: Boolean, permission: Intent) {
        if (active) return
        val selected = ComicStatus(true, source, online, "만화 앱으로 이동해 주세요.")
        status.value = selected
        try {
            ContextCompat.startForegroundService(context, Intent(context, ComicService::class.java)
                .putExtra("language", source).putExtra("online", online).putExtra("projection", permission))
        } catch (_: RuntimeException) {
            status.value = selected.copy(active = false, message = "화면 공유를 시작하지 못했습니다. 다시 시도해 주세요.")
        }
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, ComicService::class.java))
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
    private var frames: ComicFrames? = null
    private var ocr: ComicOcr? = null
    private var local = false
    private var ending = false
    private var registered = false
    private var sourceVisible = true
    private val screen = Point()
    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) end()
        }
    }

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = end()

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            sourceVisible = isVisible
            visibility()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            // A cropped / split window has no reliable absolute position in another app.
            if (width != screen.x || height != screen.y) {
                end("전체 화면으로 만화를 열고 다시 시작해 주세요.")
            }
        }
    }

    private fun visibility() {
        if (ending) return
        val display = virtual ?: return
        val visible = sourceVisible && !ComicSession.appVisible.value
        // A still reader may produce just one frame before our own activity stops.
        // Arm the consumer before attaching the surface so that frame cannot be drained
        // while hidden. Reattaching also requests a fresh page after switching apps.
        frames?.setVisible(visible)
        if (ending) return
        try {
            val target = if (visible) reader?.surface else null
            if (display.surface !== target) display.surface = target
        } catch (_: RuntimeException) {
            end("화면을 읽지 못했습니다. 만화 앱을 다시 선택해 주세요.")
            return
        }
        if (visible) {
            status("스크롤을 멈추면 말풍선을 번역합니다.")
        } else if (frames?.isReadingHint(ComicSession.status.value.message) != true) {
            status("만화 앱으로 돌아가면 번역을 계속합니다.")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == STOP || ending) {
            end()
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
            check(session.active && session.source in comicLanguages && session.source == intent.getStringExtra("language"))
            check(session.online == intent.getBooleanExtra("online", false))
            check(!runtime.running && !runtime.stopping && Settings.canDrawOverlays(this))
            check(if (session.online) app.cloudCaptionClient.isAvailable else app.offlineModels.isReady(OfflineModelPack.COMIC))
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
        screenSize(screen)
        // Cap capture bandwidth on high-resolution phones without cropping the display.
        val scale = minOf(1f, 2240f / maxOf(screen.x, screen.y), 1200f / minOf(screen.x, screen.y))
        val w = (screen.x * scale).roundToInt()
        val h = (screen.y * scale).roundToInt()
        val input = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 4)
        reader = input
        val overlay = ComicOverlay(this).also { layer = it }
        val recognizer = ComicOcr(session.source).also { ocr = it }
        local = !session.online
        val translator = if (session.online) {
            ComicTranslation(online = true) { texts -> app.cloudCaptionClient.translateComic(session.source, texts) }
        } else {
            offlineComicTranslation(scope, app.translationRepository, session.source)
        }
        frames = ComicFrames(scope, input, recognizer::read, translator, overlay, ::status, ::end)
        virtual = checkNotNull(capture.createVirtualDisplay("Comic", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, handler))
        scope.launch { ComicSession.appVisible.collect { visibility() } }
        handler.postDelayed({ end("30분이 지나 화면 공유를 종료했습니다.") }, 30 * 60_000L)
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
            end("화면 크기가 바뀌었습니다. 만화 번역을 다시 시작해 주세요.")
        }
    }

    private fun status(message: String) {
        if (ending || ComicSession.status.value.message == message) return
        ComicSession.status.value = ComicSession.status.value.copy(message = message)
        // No overlay buttons and no recognized text on the lock screen.
        if (notifications.areNotificationsEnabled()) {
            try { notifications.notify(NOTIFICATION, notification(message)) } catch (_: SecurityException) { }
        }
    }

    private fun notification(message: String): android.app.Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val home = PendingIntent.getActivity(this, 42, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 43, Intent(this, ComicService::class.java).setAction(STOP), flags)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_overlay_captions)
            .setContentTitle("만화 번역 중").setContentText(message).setOngoing(true)
            .setOnlyAlertOnce(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(home).addAction(R.drawable.overlay_stop, "번역 종료", stop).build()
    }

    private fun end(message: String = "") {
        if (ending) return
        ending = true
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        frames?.close()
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
        if (local) app.translationRepository.close()
        ComicSession.status.value = ComicSession.status.value.copy(active = false, message = message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        end()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "comic_reading"
        const val NOTIFICATION = 619
        const val STOP = "comic.stop"
    }
}
