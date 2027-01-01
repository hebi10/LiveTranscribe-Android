package com.charles.livecaptionn.overlay

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ImageButton
import androidx.appcompat.widget.AppCompatImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.charles.livecaptionn.R
import com.charles.livecaptionn.data.SettingsRepository
import com.charles.livecaptionn.settings.BubbleSide
import com.charles.livecaptionn.settings.BubbleCaptionOptions
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.settings.CorrectionHighlightPalette
import com.charles.livecaptionn.speech.RecognitionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * A separate WindowManager surface, rather than a minimized full-size popup.
 * Its window occupies only the visible button, translation and open controls.
 */
class BubbleOverlayController(
    sourceContext: Context,
    private val scope: CoroutineScope,
    private val settingsRepository: SettingsRepository,
    private val onPauseResume: () -> Unit,
    private val onStop: () -> Unit,
    private val onReconnect: (Long) -> Unit = {}
) {
    private val context = bubbleWindowContext(sourceContext)
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var density = context.resources.displayMetrics.density
    private var side = BubbleSide.RIGHT
    private var preferredY = 260
    private var storedSide = BubbleSide.RIGHT
    private var storedY = 260
    private var settingsOpen = false
    private var attached = false
    private var windowParams: WindowManager.LayoutParams? = null
    private var latestUi: OverlayUiState? = null
    private var latestSettings = CaptionSettings()
    private val presentation = BubbleCaptionPresentationState()
    private var captionVisible = false
    private var visibleMessageId: Long? = null
    private val drag = BubbleDragListener(
        bounds = ::dragBounds,
        position = { view ->
            val xy = IntArray(2).also { view.getLocationInWindow(it) }
            val lp = checkNotNull(windowParams)
            val left = if (lp.gravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.RIGHT)
                displayWidth() - root.width - lp.x else lp.x
            Point(left + xy[0], lp.y + xy[1])
        },
        move = ::moveBubble,
        dock = ::dockBubble,
        restore = ::refreshView,
    )
    private var timer: Job? = null
    private var scheduledFor: Long? = null

    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.TRANSPARENT)
    }
    private val captionRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val translatedView = TextView(context).apply {
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(dp(2).toFloat(), 1f)
        textSize = 16f
        setPadding(0, 0, 0, 0)
        setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE)
    }
    private val originalView = TextView(context).apply {
        setTextColor(OverlayColors.SUBTLE)
        textSize = 13f
        visibility = View.GONE
    }
    private val captionContent = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(8), 0, dp(8))
        addView(translatedView)
        addView(originalView)
    }
    private val captionScroll = object : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val insets = safeInsets()
            val available = (displayHeight() - insets.top - insets.bottom).coerceAtLeast(1)
            val heightLimit = View.MeasureSpec.makeMeasureSpec(
                (displayHeight() / 3).coerceAtLeast(dp(80)).coerceAtMost(available),
                View.MeasureSpec.AT_MOST
            )
            super.onMeasure(widthMeasureSpec, heightLimit)
        }
    }.apply {
        isVerticalScrollBarEnabled = true
        isFillViewport = false
        addView(captionContent)
    }
    private var pressedCaptionId: Long? = null
    private val dismissButton = object : AppCompatImageButton(
        ContextThemeWrapper(context, androidx.appcompat.R.style.Theme_AppCompat), null, 0
    ) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> pressedCaptionId = visibleMessageId
                MotionEvent.ACTION_CANCEL -> pressedCaptionId = null
            }
            return super.dispatchTouchEvent(event)
        }

        override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
            if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) pressedCaptionId = null
            return super.performAccessibilityAction(action, arguments)
        }
    }.apply {
        setImageResource(R.drawable.ic_overlay_close)
        imageTintList = ColorStateList.valueOf(Color.LTGRAY)
        setBackgroundColor(Color.TRANSPARENT)
        contentDescription = "이 자막 숨기기"
        tooltipText = contentDescription
        setOnClickListener {
            val id = pressedCaptionId ?: visibleMessageId
            pressedCaptionId = null
            if (id != null) presentation.dismiss(id)
            latestUi?.let { update(it, latestSettings) }
        }
    }
    private val captionPanel = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        background = panelBackground()
        clipToOutline = true
        addView(captionScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(dismissButton, LinearLayout.LayoutParams(dp(48), dp(48)))
    }
    private val notice = OverlayStatusView(context).apply {
        visibility = View.GONE
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = panelBackground()
    }
    private val floatingContent = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(notice)
        addView(captionPanel)
    }
    private val activityDot = GradientDrawable()
    private val bubbleButton = ImageButton(context).apply {
        setImageResource(R.drawable.ic_overlay_captions)
        styleBubble(activityDot)
        enableBubbleMoves(::dragBounds, { side to dragBounds().clampY(preferredY) }, ::dockBubble)
        contentDescription = "번역 버블 설정 열기"
        setOnClickListener {
            settingsOpen = !settingsOpen
            refreshView()
        }
        setOnTouchListener(drag)
    }
    private val menuContent = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }
    private val menu = object : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val insets = safeInsets()
            val available = bubbleMenuHeightLimit(displayHeight(), insets.top, insets.bottom, dp(48), dp(16))
            super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(
                available, View.MeasureSpec.AT_MOST))
        }
    }.apply {
        visibility = View.GONE
        background = panelBackground()
        clipToOutline = true
        isVerticalScrollBarEnabled = true
        addView(menuContent)
    }
    private val durationAction = menuAction("자막 유지 5초") {
        val values = BubbleCaptionOptions.durationsMs
        val current = latestSettings.bubbleHoldMs
        val next = values[(values.indexOf(current).coerceAtLeast(0) + 1) % values.size]
        latestSettings = latestSettings.copy(bubbleHoldMs = next)
        refreshView()
        scope.launch { settingsRepository.update { it.copy(bubbleHoldMs = next) } }
    }
    private val textSizeAction = menuAction("글자 크기 16") {
        val values = BubbleCaptionOptions.textSizesSp
        val current = latestSettings.bubbleTextSizeSp
        val next = values[(values.indexOf(current).coerceAtLeast(0) + 1) % values.size]
        latestSettings = latestSettings.copy(bubbleTextSizeSp = next)
        translatedView.textSize = next
        originalView.textSize = (next - 2f).coerceAtLeast(12f)
        refreshView()
        scope.launch { settingsRepository.update { it.copy(bubbleTextSizeSp = next) } }
    }
    private val originalAction = menuAction("원문 숨김") {
        val next = !latestSettings.bubbleShowOriginal
        latestSettings = latestSettings.copy(bubbleShowOriginal = next)
        latestUi?.let { update(it, latestSettings) }
        scope.launch { settingsRepository.update { it.copy(bubbleShowOriginal = next) } }
    }
    private val focusAction = menuAction("시청 집중 켜짐") {
        val next = !latestSettings.readingFocusMode
        latestSettings = latestSettings.copy(readingFocusMode = next)
        latestUi?.let { update(it.copy(readingFocusMode = next), latestSettings) }
        scope.launch { settingsRepository.update { it.copy(readingFocusMode = next) } }
    }
    private val pauseAction = menuAction("일시정지") { onPauseResume() }
    private val reconnectAction = menuAction("다시 연결") {
        latestUi?.takeIf { it.canReconnect }?.let { onReconnect(it.reconnectRevision) }
    }.apply { visibility = View.GONE }
    private val soundHelp = menuAction("소리 확인") {
        android.widget.Toast.makeText(context, com.charles.livecaptionn.speech.PLAYBACK_HELP,
            android.widget.Toast.LENGTH_LONG).show()
    }.apply { visibility = View.GONE }
    private val stopAction = menuAction("번역 종료") { onStop() }
    private val resetAction = menuAction("버블 위치 초기화") {
        side = BubbleSide.RIGHT
        preferredY = 260
        storedSide = side
        storedY = preferredY
        arrangeForSide()
        refreshView()
        scope.launch {
            settingsRepository.update { it.copy(bubbleSide = BubbleSide.RIGHT, bubbleY = 260) }
        }
    }
    private val statusText = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 14f
        setPadding(dp(6), dp(4), dp(6), dp(4))
        text = "번역 대기 중"
    }

    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        fitAfterLayout()
    }
    private val configurationCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            root.post {
                if (!attached) return@post
                density = context.resources.displayMetrics.density
                drag.cancel()
                bubbleButton.styleBubble(activityDot)
                dismissButton.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                captionContent.setPadding(dp(12), dp(8), 0, dp(8))
                captionPanel.background = panelBackground()
                notice.background = panelBackground()
                notice.setPadding(dp(12), dp(8), dp(12), dp(8))
                notice.refreshDimensions()
                menu.background = panelBackground()
                translatedView.textSize = latestSettings.bubbleTextSizeSp
                translatedView.setLineSpacing(dp(2).toFloat(), 1f)
                originalView.textSize = (latestSettings.bubbleTextSizeSp - 2f).coerceAtLeast(12f)
                menuContent.setPadding(dp(8), dp(8), dp(8), dp(8))
                statusText.textSize = 14f
                for (action in listOf(durationAction, textSizeAction, originalAction,
                    focusAction, resetAction, reconnectAction, soundHelp, pauseAction, stopAction)) {
                    action.textSize = 14f
                    action.minHeight = dp(48)
                    action.setPadding(dp(8), dp(4), dp(8), dp(4))
                }
                // Keep the user's stored position; fit the window to the new display only.
                arrangeForSide()
                refreshView()
                root.requestLayout()
            }
        }

        override fun onLowMemory() = Unit
    }

    init {
        menuContent.addView(statusText)
        menuContent.addView(reconnectAction)
        menuContent.addView(soundHelp)
        menuContent.addView(durationAction)
        menuContent.addView(textSizeAction)
        menuContent.addView(originalAction)
        menuContent.addView(focusAction)
        menuContent.addView(resetAction)
        menuContent.addView(pauseAction)
        menuContent.addView(stopAction)
        root.addView(captionRow)
        root.addView(menu)
    }

    fun show(settings: CaptionSettings) {
        if (attached) return
        latestSettings = settings
        side = settings.bubbleSide
        preferredY = settings.bubbleY.coerceAtLeast(0)
        storedSide = side
        storedY = preferredY
        arrangeForSide()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or edgeGravity
        lp.x = horizontalMargin()
        lp.y = fittedY(preferredY)
        windowManager.addView(root, lp)
        windowParams = lp
        attached = true
        context.registerComponentCallbacks(configurationCallbacks)
        root.addOnLayoutChangeListener(layoutListener)
        refreshView()
    }

    fun update(ui: OverlayUiState, settings: CaptionSettings) {
        val updateTextOnly = captionVisible && !settingsOpen && !drag.moving && settings == latestSettings &&
            ui.onlyLiveTranslationChanged(latestUi)
        latestUi = ui
        latestSettings = settings
        if (settings.bubbleSide != storedSide || settings.bubbleY != storedY) {
            storedSide = settings.bubbleSide
            storedY = settings.bubbleY
            side = storedSide
            preferredY = storedY.coerceAtLeast(0)
            drag.cancel()
            arrangeForSide()
        }
        val now = SystemClock.elapsedRealtime()
        val state = presentation.reduce(ui, settings.bubbleHoldMs, now)
        captionVisible = state.visible
        val last = state.message
        val previousId = visibleMessageId
        visibleMessageId = last?.id
        if (updateTextOnly && last != null && last.id == previousId && state.visible) {
            // Size changes are handled by the existing root layout listener. No menu or
            // WindowMetrics refresh is needed while a single visible sentence grows.
            translatedView.text = last.translatedText
            translatedView.measureCaptionDraw(last)
            scheduleRefresh(state.expiresAtMs, now)
            return
        }
        translatedView.textSize = settings.bubbleTextSizeSp
        originalView.textSize = (settings.bubbleTextSizeSp - 2f).coerceAtLeast(12f)
        if (last != null && last.id != previousId) {
            captionScroll.post { if (attached && visibleMessageId == last.id) captionScroll.scrollTo(0, 0) }
        }
        translatedView.text = if (last != null) correctionStyledCaption(
            last.translatedText,
            if (ui.correctionHighlightEnabled) last.correctionRanges else emptyList(),
            last.correctionHighlightUntilMs,
            CorrectionHighlightPalette.colorInt(ui.correctionColor, false),
            now
        ) else ""
        originalView.text = last?.originalText.orEmpty()
        originalView.visibility = if (state.visible && settings.supportsPairedOriginal() && settings.bubbleShowOriginal &&
            !ui.readingFocusMode && last != null && last.originalText.isNotBlank() &&
            !last.originalText.trim().equals(last.translatedText.trim(), ignoreCase = true))
            View.VISIBLE else View.GONE
        val label = overlayStatusLabel(ui)
        notice.show(ui, label)
        statusText.text = listOfNotNull(bubbleStatusLabel(ui), ui.meteredTimes).joinToString("\n")
        activityDot.setColor(when {
            ui.status == RecognitionStatus.ERROR -> OverlayColors.ERROR
            ui.stopping || ui.isPaused || ui.status == RecognitionStatus.IDLE ||
                label == NO_SPEECH_STATUS -> OverlayColors.SUBTLE
            else -> OverlayColors.MINT
        })
        refreshView()
        translatedView.measureCaptionDraw(last)
        val highlightExpiry = last?.correctionHighlightUntilMs?.takeIf {
            ui.correctionHighlightEnabled && it > now && last.correctionRanges.isNotEmpty()
        }
        scheduleRefresh(listOfNotNull(state.expiresAtMs, highlightExpiry).minOrNull(), now)
    }

    fun hide() {
        timer?.cancel()
        timer = null
        scheduledFor = null
        presentation.clear()
        visibleMessageId = null
        pressedCaptionId = null
        captionVisible = false
        if (attached) {
            attached = false
            drag.cancel()
            context.unregisterComponentCallbacks(configurationCallbacks)
            root.removeOnLayoutChangeListener(layoutListener)
            try {
                windowManager.removeViewImmediate(root)
            } catch (_: IllegalArgumentException) { }
        }
        windowParams = null
        latestUi = null
        settingsOpen = false
    }

    private fun refreshView() {
        if (!attached) return
        val hasCaption = captionVisible && !drag.moving &&
            latestUi?.stopping != true && !settingsOpen
        captionPanel.visibility = if (hasCaption) View.VISIBLE else View.GONE
        val insets = safeInsets()
        val width = bubbleCaptionWidth(displayWidth() - insets.left - insets.right, density)
        val state = latestUi?.let(::overlayStatusLabel)
        val showNotice = !settingsOpen && !drag.moving &&
            (state == NO_SPEECH_STATUS || state == RECOVERING_STATUS || state == DELAYED_STATUS ||
                latestUi?.playbackGuide != null)
        notice.visibility = if (showNotice) View.VISIBLE else View.GONE
        floatingContent.visibility = if (hasCaption || showNotice) View.VISIBLE else View.GONE
        floatingContent.gravity = edgeGravity
        val floatingWidth = if (hasCaption) width else ViewGroup.LayoutParams.WRAP_CONTENT
        floatingContent.layoutParams = LinearLayout.LayoutParams(floatingWidth, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(4), 0, dp(4), 0)
        }
        notice.layoutParams = LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = if (hasCaption) dp(4) else 0 }
        captionPanel.layoutParams = LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        menu.visibility = if (settingsOpen && !drag.moving) View.VISIBLE else View.GONE
        durationAction.text = "자막 유지 " + (latestSettings.bubbleHoldMs / 1000) + "초"
        textSizeAction.text = "글자 크기 " + latestSettings.bubbleTextSizeSp.toInt()
        originalAction.text = if (latestSettings.bubbleShowOriginal) "원문 켜짐" else "원문 숨김"
        originalAction.visibility = if (latestSettings.supportsPairedOriginal() &&
            !latestSettings.readingFocusMode) View.VISIBLE else View.GONE
        focusAction.text = if (latestSettings.readingFocusMode) "시청 집중 켜짐" else "시청 집중 꺼짐"
        val action = if (latestSettings.task == CaptionTask.TRANSCRIBE) "자막" else "번역"
        for ((toggle, selected) in listOf(originalAction to latestSettings.bubbleShowOriginal,
            focusAction to latestSettings.readingFocusMode)) {
            toggle.isSelected = selected
            toggle.setTextColor(if (selected) OverlayColors.MINT else Color.WHITE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) toggle.stateDescription = if (selected) "켜짐" else "꺼짐"
        }
        pauseAction.text = if (latestUi?.isPaused == true) "$action 재개" else "일시정지"
        reconnectAction.visibility = if (latestUi?.canReconnect == true) View.VISIBLE else View.GONE
        soundHelp.visibility = if (state == NO_SPEECH_STATUS) View.VISIBLE else View.GONE
        pauseAction.setTextColor(OverlayColors.MINT)
        stopAction.text = "$action 종료"
        pauseAction.isEnabled = latestUi?.stopping != true
        stopAction.isEnabled = latestUi?.stopping != true
        menu.layoutParams = LinearLayout.LayoutParams(
            width,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        bubbleButton.contentDescription = if (settingsOpen) "$action 버블 설정 닫기" else "$action 버블 설정 열기"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            bubbleButton.stateDescription = latestUi?.let(::overlayStatusLabel)
        }
        fitAfterLayout()
    }

    private fun scheduleRefresh(deadline: Long?, now: Long) {
        if (scheduledFor == deadline) return
        timer?.cancel()
        timer = null
        scheduledFor = deadline
        if (deadline == null) return
        timer = scope.launch {
            delay((deadline - now).coerceAtLeast(1L))
            scheduledFor = null
            latestUi?.let { update(it, latestSettings) }
        }
    }

    private val edgeGravity: Int
        get() = if (side == BubbleSide.RIGHT) Gravity.RIGHT else Gravity.LEFT

    private fun arrangeForSide() {
        captionRow.gravity = Gravity.TOP or edgeGravity
        val buttonParams = LinearLayout.LayoutParams(dp(48), dp(48))
        if (bubbleButton.parent == null) captionRow.addView(bubbleButton, buttonParams)
        else bubbleButton.layoutParams = buttonParams
        val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val index = if ((side == BubbleSide.RIGHT) != rtl) 0 else 1
        if (captionRow.indexOfChild(floatingContent) != index) {
            captionRow.removeView(floatingContent)
            captionRow.addView(floatingContent, index)
        }
        root.gravity = Gravity.TOP or edgeGravity
    }

    private fun fitAfterLayout() {
        if (!attached || drag.moving) return
        val lp = windowParams ?: return
        val fitted = fittedY(preferredY)
        val gravity = Gravity.TOP or edgeGravity
        val horizontalMargin = horizontalMargin()
        if (lp.y != fitted || lp.gravity != gravity || lp.x != horizontalMargin) {
            lp.y = fitted
            lp.gravity = gravity
            lp.x = horizontalMargin
            applyWindowPosition(lp)
        }
    }

    private fun applyWindowPosition(lp: WindowManager.LayoutParams) {
        try {
            windowManager.updateViewLayout(root, lp)
        } catch (_: IllegalArgumentException) {
            hide()
            onStop()
        } catch (_: SecurityException) {
            hide()
            onStop()
        }
    }

    private fun fittedY(y: Int): Int {
        val area = displayBounds()
        val insets = safeInsets()
        return fittedBubbleY(y, area.height(), insets.top, insets.bottom,
            root.height.coerceAtLeast(dp(48)))
    }

    private fun displayBounds(): Rect =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            windowManager.currentWindowMetrics.bounds
        else Rect(0, 0, context.resources.displayMetrics.widthPixels,
            context.resources.displayMetrics.heightPixels)

    private fun safeInsets(): Rect =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val system = windowManager.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            Rect(system.left, system.top, system.right, system.bottom)
        } else Rect(0, dp(24), 0, dp(24))

    private fun horizontalMargin(): Int {
        val insets = safeInsets()
        val travel = (displayWidth() - insets.left - insets.right - dp(48)).coerceAtLeast(0)
        return minOf(dp(8), travel / 2) + if (side == BubbleSide.RIGHT) insets.right else insets.left
    }

    private fun panelBackground() = GradientDrawable().apply {
        setColor(Color.argb(235, 18, 20, 25))
        setStroke(dp(1), OverlayColors.BORDER)
        cornerRadius = dp(16).toFloat()
    }

    private fun displayWidth(): Int = displayBounds().width()
    private fun displayHeight(): Int = displayBounds().height()
    private fun dp(value: Int): Int = (value * density).roundToInt()

    private fun menuAction(label: String, action: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { action() }
        }

    private fun dragBounds(): BubbleBounds {
        val display = displayBounds()
        val bars = safeInsets()
        return BubbleBounds(OverlayBounds(bars.left, bars.top, display.width() - bars.right,
            display.height() - bars.bottom), dp(48), dp(8))
    }

    private fun moveBubble(x: Int, y: Int) {
        val lp = windowParams ?: return
        // Keep the same touch target attached while the window shrinks to the button.
        floatingContent.visibility = View.GONE
        menu.visibility = View.GONE
        lp.gravity = Gravity.TOP or Gravity.LEFT
        lp.x = x
        lp.y = y
        applyWindowPosition(lp)
    }

    private fun dockBubble(target: BubbleSide, y: Int) {
        if (!attached) return
        settingsOpen = false
        side = target
        preferredY = y
        arrangeForSide()
        refreshView()
        scope.launch {
            settingsRepository.update { it.copy(bubbleSide = target, bubbleY = y) }
        }
    }
}

private fun bubbleWindowContext(source: Context): Context {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return source
    val display = (source.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
        .getDisplay(Display.DEFAULT_DISPLAY) ?: return source
    return source.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
}
