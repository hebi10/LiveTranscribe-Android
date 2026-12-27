package com.charles.livecaptionn.overlay

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.TextUtils
import android.view.Gravity
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.charles.livecaptionn.R
import com.charles.livecaptionn.data.SettingsRepository
import com.charles.livecaptionn.settings.CaptionDisplayMode
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.settings.CorrectionHighlightPalette
import com.charles.livecaptionn.ui.l10n.UiStrings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

class OverlayController(
    context: Context,
    private val scope: CoroutineScope,
    private val settingsRepository: SettingsRepository,
    private val onPauseResume: () -> Unit,
    private val onClose: () -> Unit,
    private val onToggleMinimize: () -> Unit,
    private val onAcceptLanguageSuggestion: (String) -> Unit,
    private val onDismissLanguageSuggestion: (String) -> Unit,
    private val uiStrings: () -> UiStrings = { UiStrings.EMPTY }
) {
    // A service context does not track the configuration of the overlay's display area.
    private val context = overlayWindowContext(context)
    private val wm = this.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var density = this.context.resources.displayMetrics.density
    private var root: FrameLayout? = null
    private var normalHeader: LinearLayout? = null
    private var minimizedHeader: LinearLayout? = null
    private var minimizedPauseButton: PopupActionButton? = null
    private var minimizedCloseButton: PopupActionButton? = null
    private var minimizedRestoreButton: PopupActionButton? = null
    private var statusText: OverlayStatusView? = null
    private var grip: View? = null
    private var compactBar: LinearLayout? = null
    private var speechHelpButton: ImageButton? = null
    private var speechHelpOpen = false
    private var statusDetail: TextView? = null
    private var statusInformation: TextView? = null
    private var controls: LinearLayout? = null
    private var controlsViewport: ScrollView? = null
    private var actionsGrid: LinearLayout? = null
    private var actionsLayout: Pair<Int, Boolean>? = null
    private var canShowOriginal = true
    private var isTranscription = false
    private var moveHandle: TextView? = null
    private var translatedText: TextView? = null
    private var chatContainer: LinearLayout? = null
    private var body: ScrollView? = null
    private var pauseButton: PopupActionButton? = null
    private var expandButton: PopupActionButton? = null
    private var modeButton: ImageButton? = null
    private var sourceButton: ImageButton? = null
    private var focusButton: ImageButton? = null
    private var minButton: ImageButton? = null
    private var closeButton: ImageButton? = null
    private var expandedPauseButton: ImageButton? = null
    private var collapseButton: ImageButton? = null
    private var latestAction: ImageButton? = null
    private var suggestionBar: LinearLayout? = null
    private var suggestionLabel: TextView? = null
    private var suggestionCode: String? = null
    private val suggestionChoices = mutableListOf<TextView>()
    private val buttons = mutableListOf<ImageButton>()
    private val buttonStyles = mutableMapOf<ImageButton, Pair<Int, Boolean>>()
    private val controlLabels = mutableMapOf<ImageButton, TextView>()
    private val chatRows = linkedMapOf<Long, ChatRow>()
    private var params: WindowManager.LayoutParams? = null
    // Only explicit move/resize actions change the preference; fitting is presentation-only.
    private var geometryState: OverlayGeometryState? = null
    private var lastSettingsGeometry: OverlayGeometryPreference? = null
    private var geometryJob: Job? = null
    private var latestUi: OverlayUiState? = null
    private var lastContent: CaptionContent? = null
    private var lastAppearance: CaptionAppearance? = null
    private var followingLatest = true
    private var pendingViewport: PendingViewport? = null
    private var scrollRevision = 0
    private var scrollPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null

    private data class ChatRow(val container: LinearLayout, val translated: TextView, val source: TextView)
    private data class CaptionContent(
        val mode: CaptionDisplayMode,
        val display: OverlayTextDisplay,
        val messages: List<OverlayCaptionMessage>,
        val showOriginal: Boolean,
        val correctionColor: String
    )
    private data class CaptionAppearance(val themeId: String, val fontId: String, val sizeSp: Float,
        val focusReading: Boolean)
    private data class PendingViewport(
        val following: Boolean,
        val position: OverlayScrollPosition,
        val revealLatest: Boolean = false
    )

    private val configurationCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            root?.post {
                preserveViewport()
                density = context.resources.displayMetrics.density
                geometryState?.updateDensity(density)
                refreshDimensions()
                clampWindow()
                restoreViewportAfterLayout()
            }
        }
        override fun onLowMemory() = Unit
    }

    fun show(initialX: Int, initialY: Int, widthDp: Int, heightDp: Int) {
        if (root != null) return
        density = context.resources.displayMetrics.density
        val preferred = OverlayGeometryPreference(initialX, initialY, widthDp, heightDp)
        geometryState = OverlayGeometryState(preferred, density)
        lastSettingsGeometry = preferred
        val geometry = normalDisplayGeometry() ?: return
        val p = WindowManager.LayoutParams(
            geometry.width, geometry.height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = geometry.x
            y = geometry.y
        }
        params = p
        val frame = FrameLayout(context)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = flatBackground(withAlpha(OverlayColors.MIDNIGHT, 217))
            foreground = flatBackground(Color.TRANSPARENT).apply { setStroke(dp(1), OverlayColors.BORDER) }
            clipToOutline = true
            setPadding(0, 0, 0, 0)
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(48)
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            setPadding(dp(8), dp(8), dp(8), 0)
            setOnTouchListener(DragTouchListener())
        }
        normalHeader = header
        grip = View(context).apply {
            background = flatBackground(0x66FFFFFF).apply { cornerRadius = dp(2).toFloat() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(4))
        }
        statusText = OverlayStatusView(context).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minimumHeight = dp(36)
            setPaddingRelative(dp(8), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            tooltipText = "상단을 끌어 자막 창 이동"
            isFocusable = true
            setOnTouchListener(DragTouchListener())
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.overlay_move_left, "자막 창 왼쪽으로 이동"))
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.overlay_move_right, "자막 창 오른쪽으로 이동"))
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.overlay_move_up, "자막 창 위로 이동"))
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.overlay_move_down, "자막 창 아래로 이동"))
                }
                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                    when (action) {
                        R.id.overlay_move_left -> moveBy(-dp(24), 0)
                        R.id.overlay_move_right -> moveBy(dp(24), 0)
                        R.id.overlay_move_up -> moveBy(0, -dp(24))
                        R.id.overlay_move_down -> moveBy(0, dp(24))
                        else -> return super.performAccessibilityAction(host, action, args)
                    }
                    return true
                }
            }
        }
        pauseButton = PopupActionButton(context, "일시정지", uiStrings()["Pause captioning"],
            primary = true, weight = 1.3f, onClick = onPauseResume)
        expandedPauseButton = makeButton(R.drawable.ic_overlay_pause, "Pause captioning", onPauseResume)
        expandButton = PopupActionButton(context, "메뉴", uiStrings()["Expand controls"], onClick = ::toggleControls).apply {
            setAction("메뉴", uiStrings()["Expand controls"], R.drawable.ic_overlay_expand)
        }
        val resizeHandle = makeButton(R.drawable.ic_overlay_resize, "끌어서 자막 창 크기 조절") {
            android.widget.Toast.makeText(context, "모서리를 끌어 창 크기를 조절하세요", android.widget.Toast.LENGTH_SHORT).show()
        }
        collapseButton = makeButton(R.drawable.ic_overlay_collapse, "Collapse controls", ::toggleControls)
        latestAction = makeButton(R.drawable.ic_overlay_latest, "Latest captions") {
            cancelPendingScroll()
            pendingViewport = PendingViewport(true, OverlayScrollPosition(null, 0, 0), revealLatest = true)
            restoreViewportAfterLayout()
        }.apply { visibility = View.GONE }
        speechHelpButton = makeButton(android.R.drawable.ic_menu_help, "음성 인식 도움말") {
            val current = latestUi ?: return@makeButton
            speechHelpOpen = !speechHelpOpen
            update(current)
        }.apply { visibility = View.GONE }
        header.addView(grip)
        header.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(statusText)
            addView(latestAction)
            addView(speechHelpButton)
            addView(collapseButton)
        }, LinearLayout.LayoutParams(-1, -2))
        compactBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(6), 0, dp(6), dp(2))
            addView(pauseButton?.view)
            addView(expandButton?.view)
            addView(resizeHandle)
        }

        minimizedPauseButton = PopupActionButton(context, "일시정지", uiStrings()["Pause captioning"],
            primary = true, weight = 1.25f, onClick = onPauseResume)
        minimizedRestoreButton = PopupActionButton(context, "펼치기", uiStrings()["Restore overlay"],
            onClick = onToggleMinimize)
        minimizedCloseButton = PopupActionButton(context, "종료", "번역 종료 후 자막 창 닫기",
            destructive = true, onClick = onClose)
        for (button in listOfNotNull(minimizedPauseButton, minimizedRestoreButton, minimizedCloseButton)) {
            button.view.setOnTouchListener(DragTouchListener(performClickOnTap = true))
        }
        moveHandle = TextView(context).apply {
            text = "이동"
            textSize = 12f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setSingleLine(true)
            contentDescription = "자막 창 이동"
            isFocusable = true
            accessibilityDelegate = statusText?.accessibilityDelegate
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setOnTouchListener(DragTouchListener())
        }
        minimizedHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, dp(OverlayChromeMetrics.MINIMIZED_HEIGHT_DP))
            setPadding(dp(8), 0, dp(8), 0)
            visibility = View.GONE
            addView(moveHandle)
            addView(minimizedPauseButton?.view)
            addView(minimizedRestoreButton?.view)
            addView(minimizedCloseButton?.view)
        }

        controls = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        actionsGrid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        modeButton = makeButton(R.drawable.ic_overlay_captions, "Switch to chat view") {
            val ui = latestUi ?: return@makeButton
            val mode = if (ui.displayMode == CaptionDisplayMode.CHAT) CaptionDisplayMode.CAPTIONS else CaptionDisplayMode.CHAT
            update(ui.copy(displayMode = mode))
            scope.launch { settingsRepository.update { it.copy(captionDisplayMode = mode) } }
        }
        sourceButton = makeButton(R.drawable.ic_overlay_source, "Show original text") {
            val ui = latestUi ?: return@makeButton
            val showOriginal = !ui.showOriginal
            update(ui.copy(showOriginal = showOriginal))
            scope.launch { settingsRepository.update { it.copy(showOriginal = showOriginal) } }
        }
        minButton = makeButton(R.drawable.ic_overlay_minimize, "Minimize overlay", onToggleMinimize)
        closeButton = makeButton(R.drawable.overlay_stop, "번역 종료", onClose)
        focusButton = makeButton(android.R.drawable.ic_menu_view, "시청 집중 모드 켜기") {
            val current = latestUi ?: return@makeButton
            if (current.stopping) return@makeButton
            val enabled = !current.readingFocusMode
            update(current.copy(readingFocusMode = enabled))
            scope.launch { settingsRepository.update { it.copy(readingFocusMode = enabled) } }
        }
        listOf(minButton to "최소화", expandedPauseButton to "일시정지", closeButton to "종료",
            sourceButton to "원문", focusButton to "집중", modeButton to "최근 자막").forEach { (button, label) ->
            if (button != null) makeLabeledControl(button, label)
        }
        controls?.addView(actionsGrid)
        statusDetail = TextView(context).apply {
            textSize = 12f
            minLines = 1
            visibility = View.GONE
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, dp(4))
        }
        statusInformation = TextView(context).apply {
            textSize = 12f
            minLines = 1
            visibility = View.GONE
        }
        controls?.addView(createLanguageSuggestionBar())
        controls?.addView(statusInformation)
        val tools = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), dp(4))
            addView(statusDetail)
            addView(controls)
        }
        // On short displays keep the controls scrollable without covering the caption or its resize handle.
        controlsViewport = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = View.MeasureSpec.getSize(heightMeasureSpec)
                val limit = (available - dp(56)).coerceAtLeast(dp(48)).coerceAtMost(available)
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            addView(tools)
        }

        translatedText = makeCaptionText(CaptionSettings().textSizeSp)
        chatContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val scrollContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(-1, -2)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(3), dp(14), dp(3))
            addView(translatedText)
            addView(chatContainer)
        }
        body = ScrollView(context).apply {
            addView(scrollContent)
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            isFillViewport = true
            isVerticalScrollBarEnabled = true
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    cancelPendingScroll()
                }
                false
            }
            setOnScrollChangeListener { _, _, _, _, _ ->
                if (pendingViewport == null && latestUi?.minimized != true) {
                    followingLatest = isAtBottom()
                    updateLatestAction()
                }
            }
        }
        container.addView(header)
        container.addView(minimizedHeader)
        container.addView(body)
        container.addView(compactBar)
        container.addView(controlsViewport)
        frame.addView(container)

        // The compact menu and resize handle are separate targets. Preserve expanded drag and TalkBack.
        for (handle in listOfNotNull(resizeHandle, collapseButton)) handle.apply {
            setOnTouchListener(ResizeTouchListener())
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, uiStrings()["Enlarge caption window"]))
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, uiStrings()["Shrink caption window"]))
                }
                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                    when (action) {
                        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> resizeBy(dp(24))
                        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> resizeBy(-dp(24))
                        else -> return super.performAccessibilityAction(host, action, args)
                    }
                    return true
                }
            }
        }
        root = frame
        try {
            wm.addView(frame, p)
            context.registerComponentCallbacks(configurationCallbacks)
            geometryJob = scope.launch {
                settingsRepository.settingsFlow.collect { settings ->
                    val next = OverlayGeometryPreference(settings.overlayX, settings.overlayY,
                        settings.overlayWidthDp, settings.overlayHeightDp)
                    val paired = settings.supportsPairedOriginal()
                    val transcribing = settings.task == CaptionTask.TRANSCRIBE
                    if (paired != canShowOriginal || transcribing != isTranscription) {
                        canShowOriginal = paired
                        isTranscription = transcribing
                        actionsLayout = null
                        latestUi?.let { update(it) }
                    }
                    if (next != lastSettingsGeometry) {
                        lastSettingsGeometry = next
                        preserveViewport()
                        geometryState?.updatePreference(next)
                        clampWindow()
                        restoreViewportAfterLayout()
                    }
                }
            }
        } catch (t: Throwable) {
            root = null
            params = null
            throw t
        }
    }

    private fun toggleControls() {
        val ui = latestUi ?: return
        val expanded = !ui.controlsExpanded
        update(ui.copy(controlsExpanded = expanded))
        scope.launch { settingsRepository.update { it.copy(overlayControlsExpanded = expanded) } }
    }

    fun update(ui: OverlayUiState) {
        val frame = root ?: return
        val container = frame.getChildAt(0) as? LinearLayout ?: return
        val previous = latestUi
        val rendered = lastContent
        if (rendered != null && lastAppearance != null && ui.onlyLiveTranslationChanged(previous)) {
            val tail = ui.messages.last()
            val row = chatRows[tail.id]
            if (row != null && rendered.messages.lastOrNull()?.id == tail.id) {
                latestUi = ui
                if (followingLatest && pendingViewport == null) {
                    pendingViewport = PendingViewport(true, OverlayScrollPosition(null, 0, 0), revealLatest = true)
                } else {
                    preserveViewport()
                    pendingViewport = pendingViewport?.let { it.copy(revealLatest = it.following) }
                }
                row.translated.text = tail.translatedText
                lastContent = rendered.copy(messages = visibleOverlayMessages(ui), display = computeOverlayTextDisplay(ui))
                restoreViewportAfterLayout()
                row.translated.measureCaptionDraw(tail)
                return
            }
        }
        val chrome = overlayChromeState(ui, followingLatest)
        val offerHelp = chrome.normalHeader && !chrome.expandedControls && overlayStatusLabel(ui) == NO_SPEECH_STATUS
        if (!offerHelp) speechHelpOpen = false
        speechHelpButton?.visibility = if (offerHelp) View.VISIBLE else View.GONE
        setButton(speechHelpButton, android.R.drawable.ic_menu_help,
            if (speechHelpOpen) "음성 인식 도움말 닫기" else "음성 인식 도움말")
        val detail = if (speechHelpOpen) "영상의 음량을 확인하세요. 일부 앱은 소리 캡처를 허용하지 않습니다."
            else overlayNoticeDetail(ui).orEmpty()
        val suggestionVisibilityChanged = previous != null && ui.controlsExpanded && !ui.minimized &&
            (previous.suggestedLanguageCode != null) != (ui.suggestedLanguageCode != null)
        val layoutChanged = (!ui.minimized && actionsLayout == null) || previous == null || previous.minimized != ui.minimized ||
            previous.controlsExpanded != ui.controlsExpanded || suggestionVisibilityChanged ||
            showsOverlayNotice(previous) != showsOverlayNotice(ui) ||
            (statusDetail?.visibility == View.VISIBLE) != (detail.isNotBlank() && !ui.minimized) ||
            (ui.controlsExpanded && !ui.minimized && previous.information.isNullOrBlank() != ui.information.isNullOrBlank())
        if (layoutChanged) preserveViewport()
        latestUi = ui
        val theme = OverlayThemeCatalog.find(ui.themeId)
        val font = OverlayFontCatalog.find(ui.fontId)
        val s = uiStrings()
        val focusCaption = ui.readingFocusMode && ui.displayMode == CaptionDisplayMode.CAPTIONS
        val effectiveOpacity = popupOpacity(ui.opacity, focusCaption)
        val radius = dp(if (ui.minimized) 28 else 18).toFloat()
        (container.background as? GradientDrawable)?.apply {
            setColor(withAlpha(theme.backgroundRgb, (effectiveOpacity * 255).roundToInt()))
            cornerRadius = radius
        }
        (container.foreground as? GradientDrawable)?.cornerRadius = radius
        statusText?.show(ui)
        statusDetail?.apply {
            setTextColor(withAlpha(theme.textRgb, 200))
            setTypefaceIfChanged(this, font.typeface)
            setTextIfChanged(this, detail)
            visibility = if (detail.isNotBlank() && !ui.minimized) View.VISIBLE else View.GONE
            contentDescription = detail
        }
        statusInformation?.apply {
            val information = ui.information.orEmpty()
            setTextColor(withAlpha(theme.textRgb, 200))
            setTypefaceIfChanged(this, font.typeface)
            setTextIfChanged(this, information)
            visibility = if (information.isNotBlank()) View.VISIBLE else View.GONE
            contentDescription = information
        }
        for (button in listOf(pauseButton?.view, minimizedPauseButton?.view, expandedPauseButton,
            closeButton, minimizedCloseButton?.view)) {
            button?.isEnabled = chrome.stopEnabled
            button?.alpha = if (chrome.stopEnabled) 1f else 0.4f
        }
        normalHeader?.visibility = if (chrome.normalHeader) View.VISIBLE else View.GONE
        minimizedHeader?.visibility = if (chrome.minimizedHeader) View.VISIBLE else View.GONE
        controlsViewport?.visibility = if (chrome.expandedControls || (detail.isNotBlank() && !ui.minimized))
            View.VISIBLE else View.GONE
        if (previous?.controlsExpanded != ui.controlsExpanded) controlsViewport?.scrollTo(0, 0)
        controls?.visibility = if (chrome.expandedControls) View.VISIBLE else View.GONE
        compactBar?.visibility = if (chrome.normalHeader && !chrome.expandedControls) View.VISIBLE else View.GONE
        collapseButton?.visibility = if (chrome.expandedControls) View.VISIBLE else View.GONE
        body?.visibility = if (chrome.captionBody) View.VISIBLE else View.GONE
        val pauseIcon = if (ui.isPaused) R.drawable.ic_overlay_play else R.drawable.ic_overlay_pause
        val pauseLabel = if (ui.isPaused) "재개" else "일시정지"
        val pauseKey = if (ui.isPaused) "Resume captioning" else "Pause captioning"
        pauseButton?.setAction(pauseLabel, s[pauseKey], pauseIcon)
        minimizedPauseButton?.setAction(pauseLabel, s[pauseKey], pauseIcon)
        setButton(expandedPauseButton, pauseIcon, pauseKey)
        setControlLabel(expandedPauseButton, pauseLabel)
        setButton(collapseButton, R.drawable.ic_overlay_collapse, "Collapse controls")
        val listMode = ui.displayMode == CaptionDisplayMode.CHAT
        setButton(modeButton, if (listMode) R.drawable.ic_overlay_chat else R.drawable.ic_overlay_source,
            if (listMode) "Switch to caption view" else "Switch to chat view")
        modeButton?.isSelected = listMode
        modeButton?.isEnabled = !ui.stopping
        sourceButton?.isSelected = ui.showOriginal && !focusCaption && canShowOriginal
        sourceButton?.isEnabled = !focusCaption && canShowOriginal && !ui.stopping
        setButton(sourceButton, R.drawable.ic_overlay_captions, when {
            focusCaption -> "집중 모드에서 원문 숨김"
            ui.showOriginal -> "Hide original text"
            else -> "Show original text"
        })
        focusButton?.isSelected = ui.readingFocusMode
        focusButton?.isEnabled = !ui.stopping
        setButton(focusButton, android.R.drawable.ic_menu_view,
            if (ui.readingFocusMode) "시청 집중 모드 끄기" else "시청 집중 모드 켜기")
        val stopLabel = if (isTranscription) "자막 종료" else "번역 종료"
        setButton(closeButton, R.drawable.overlay_stop, stopLabel)
        setControlLabel(closeButton, stopLabel)
        setControlLabel(sourceButton, when {
            focusCaption -> "원문 숨김"
            ui.showOriginal -> "원문 숨기기"
            else -> "원문 보기"
        })
        setControlLabel(focusButton, if (ui.readingFocusMode) "집중 해제" else "집중 모드")
        setControlLabel(modeButton, if (listMode) "최근 자막" else "자막 목록")
        minimizedCloseButton?.setAction("종료", "$stopLabel 후 자막 창 닫기")
        for (toggle in listOfNotNull(sourceButton, focusButton, modeButton)) {
            val state = if (toggle.isSelected) "켜짐" else "꺼짐"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) toggle.stateDescription = state
            else toggle.contentDescription = "${toggle.contentDescription}, $state"
        }
        for (button in buttons) {
            val color = if (button === closeButton) OverlayColors.ERROR else theme.textRgb
            applyButtonStyle(button, color, button.isSelected || button === expandedPauseButton)
        }
        for ((button, label) in controlLabels) {
            label.setTextColor(when {
                button === closeButton -> OverlayColors.ERROR
                button.isSelected -> OverlayColors.MINT
                else -> theme.textRgb
            })
            setTypefaceIfChanged(label, font.typeface)
            label.isEnabled = button.isEnabled
            button.alpha = if (button.isEnabled) 1f else 0.5f
            label.alpha = button.alpha
            (label.parent as? View)?.isEnabled = button.isEnabled
        }
        setButton(latestAction, R.drawable.ic_overlay_latest, "Latest captions")
        suggestionCode = ui.suggestedLanguageCode.takeUnless { ui.stopping }
        suggestionLabel?.apply {
            setTextColor(theme.textRgb)
            setTextIfChanged(this, when (ui.suggestedLanguageCode) {
                "en" -> "영어 음성 감지 (2회)\n변경 시 종료됩니다.\n앱에서 다시 시작하세요."
                "ja" -> "일본어 음성 감지 (2회)\n변경 시 종료됩니다.\n앱에서 다시 시작하세요."
                else -> ""
            })
        }
        suggestionBar?.visibility = if (ui.suggestedLanguageCode != null) View.VISIBLE else View.GONE
        (listOfNotNull(suggestionLabel) + suggestionChoices).forEach {
            it.setTextColor(theme.textRgb)
            setTypefaceIfChanged(it, font.typeface)
            it.isEnabled = !ui.stopping
            it.alpha = if (ui.stopping) 0.4f else 1f
        }

        val display = computeOverlayTextDisplay(ui).let {
            when {
                it.translatedText != "…" || ui.messages.isNotEmpty() -> it
                overlayStatusLabel(ui) == NO_SPEECH_STATUS -> it.copy(
                    translatedText = "소리가 들리면 자동으로 인식합니다", translatedTextSizeSp = minOf(ui.textSizeSp, 15f))
                ui.isPaused -> it.copy(translatedText = "재개를 누르면 다시 듣습니다")
                showsOverlayNotice(ui) -> it.copy(translatedText = "")
                ui.stableCaptions -> it.copy(translatedText = s["Captions appear in short speech segments"])
                else -> it
            }
        }
        val content = CaptionContent(ui.displayMode, display, visibleOverlayMessages(ui),
            canShowOriginal && !focusCaption && ui.showOriginal, ui.correctionColor)
        val appearance = CaptionAppearance(ui.themeId, ui.fontId, ui.textSizeSp, focusCaption)
        // A recognizer status/detail update must not rewrite caption text or move its viewport.
        if (content != lastContent || appearance != lastAppearance) {
            preserveViewport()
            if (content.messages.lastOrNull() != lastContent?.messages?.lastOrNull()) {
                pendingViewport = pendingViewport?.let { it.copy(revealLatest = it.following) }
            }
            renderCaptions(content, theme.textRgb, font.typeface,
                if (ui.fontId == OverlayFontCatalog.FREE_FONT_ID)
                    Typeface.create("sans-serif-medium", Typeface.NORMAL) else font.typeface)
            lastContent = content
            lastAppearance = appearance
            restoreViewportAfterLayout()
            content.messages.lastOrNull()?.let { chatRows[it.id]?.translated?.measureCaptionDraw(it) }
        }
        if (layoutChanged) {
            clampWindow()
            restoreViewportAfterLayout()
        }
        updateLatestAction()
    }

    private fun renderCaptions(content: CaptionContent, color: Int, typeface: Typeface, translationTypeface: Typeface) {
        val display = content.display
        val chat = content.mode == CaptionDisplayMode.CHAT
        val focusing = latestUi?.readingFocusMode == true && !chat
        // Reuse the same translated/source pair per segment in both modes. The idle placeholder
        // is separate, so a revision never replaces a row or loses a character-based scroll anchor.
        translatedText?.let {
            it.visibility = if (content.messages.isEmpty()) View.VISIBLE else View.GONE
            if (content.messages.isEmpty()) {
                setTextIfChanged(it, display.translatedText)
                applyCaptionStyle(it, color, translationTypeface, display.translatedTextSizeSp)
            }
        }
        chatContainer?.visibility = if (content.messages.isNotEmpty()) View.VISIBLE else View.GONE
        val parent = chatContainer ?: return
        val retainedIds = content.messages.mapTo(mutableSetOf()) { it.id }
        val removed = chatRows.keys.filter { it !in retainedIds }
        for (id in removed) chatRows.remove(id)?.let { parent.removeView(it.container) }
        content.messages.forEachIndexed { index, message ->
            val row = chatRows.getOrPut(message.id) {
                val translated = makeCaptionText(display.translatedTextSizeSp)
                val source = makeCaptionText(display.originalTextSizeSp)
                val rowContainer = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, 0, 0, dp(10))
                    addView(translated)
                    addView(source)
                }
                ChatRow(rowContainer, translated, source)
            }
            if (parent.getChildAt(index) !== row.container) {
                parent.removeView(row.container)
                parent.addView(row.container, index)
            }
            val previous = !chat && index != content.messages.lastIndex
            val current = !chat && !previous
            row.container.setPadding(0, 0, 0, if (index == content.messages.lastIndex) 0 else dp(10))
            row.translated.gravity = if (chat) Gravity.START else Gravity.CENTER
            row.source.gravity = row.translated.gravity
            row.translated.breakStrategy = if (focusing) LineBreaker.BREAK_STRATEGY_BALANCED else LineBreaker.BREAK_STRATEGY_SIMPLE
            row.translated.setLineSpacing(dp(if (focusing) 4 else 2).toFloat(), 1.05f)
            row.source.setPadding(0, dp(4), 0, 0)
            val translated = message.translatedText.ifBlank { message.originalText }.ifBlank { "…" }
            val sourceVisible = content.showOriginal && !previous && message.originalText.isNotBlank() &&
                !message.originalText.trim().equals(translated.trim(), ignoreCase = true)
            row.translated.text = correctionStyledCaption(translated, message.correctionRanges,
                message.correctionHighlightUntilMs,
                CorrectionHighlightPalette.colorInt(content.correctionColor, false))
            setTextIfChanged(row.source, message.originalText)
            row.source.visibility = if (sourceVisible) View.VISIBLE else View.GONE
            applyCaptionStyle(row.translated, if (previous) withAlpha(color, 186) else color,
                if (current) Typeface.DEFAULT_BOLD else translationTypeface,
                if (previous) (display.translatedTextSizeSp * 0.85f).coerceAtLeast(14f) else display.translatedTextSizeSp)
            applyCaptionStyle(row.source, withAlpha(color, 180), typeface, display.originalTextSizeSp)
        }
    }

    private fun preserveViewport() {
        if (pendingViewport != null) return
        val scroll = body ?: return
        pendingViewport = PendingViewport(followingLatest, captureOverlayScrollPosition(scroll.scrollY, rowBounds()))
    }

    private fun restoreViewportAfterLayout() {
        val frame = root ?: return
        // The listener reads the latest pending viewport. Bursts need just one callback per frame.
        if (pendingViewport == null || scrollPreDrawListener != null) return
        val revision = ++scrollRevision
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (frame.viewTreeObserver.isAlive) frame.viewTreeObserver.removeOnPreDrawListener(this)
                if (scrollPreDrawListener === this) scrollPreDrawListener = null
                if (root !== frame || scrollRevision != revision) return true
                val viewport = pendingViewport ?: return true
                val scroll = body ?: return true
                if (latestUi?.minimized == true) return true // Keep the anchor until restoration.
                val target = when {
                    !viewport.revealLatest -> restoreOverlayScrollY(viewport.position, rowBounds(), maximumScrollY())
                    lastContent?.messages?.lastOrNull()?.liveTranslation == true -> maximumScrollY()
                    else -> latestOverlayScrollY(rowBounds(), maximumScrollY())
                }
                scroll.scrollTo(0, target)
                // Manual reading owns its anchor even when new translations arrive.
                followingLatest = shouldFollowOverlayAfterRestore(viewport.following, isAtBottom())
                pendingViewport = null
                updateLatestAction()
                return true
            }
        }
        scrollPreDrawListener = listener
        frame.viewTreeObserver.addOnPreDrawListener(listener)
        frame.invalidate()
    }

    private fun cancelPendingScroll() {
        scrollPreDrawListener?.let { listener ->
            root?.viewTreeObserver?.let { if (it.isAlive) it.removeOnPreDrawListener(listener) }
        }
        scrollPreDrawListener = null
        pendingViewport = null
        scrollRevision++
    }

    private fun rowBounds(): List<OverlayRowBounds> {
        // Use the rendered rows: latestUi may already describe the next layout.
        val parent = chatContainer ?: return emptyList()
        return (0 until parent.childCount).mapNotNull { index ->
            val child = parent.getChildAt(index)
            val entry = chatRows.entries.firstOrNull { it.value.container === child } ?: return@mapNotNull null
            val rowTop = parent.top + child.top
            val row = entry.value
            val translated = messageLines(row.translated, rowTop + row.translated.top, 0, row.translated.length())
            val source = if (row.source.visibility == View.VISIBLE) {
                messageLines(row.source, rowTop + row.source.top, 0, row.source.length(), source = true)
            } else emptyList()
            OverlayRowBounds(entry.key, translated.firstOrNull()?.top ?: rowTop,
                parent.top + child.bottom, translated + source,
                liveTranslation = lastContent?.messages?.getOrNull(index)?.liveTranslation == true)
        }
    }

    private fun messageLines(
        view: TextView,
        viewTop: Int,
        start: Int,
        end: Int,
        source: Boolean = false
    ): List<OverlayLineBounds> {
        val layout = view.layout ?: return emptyList()
        if (start >= end || start >= view.length()) return emptyList()
        val firstLine = layout.getLineForOffset(start)
        val lastLine = layout.getLineForOffset((end - 1).coerceAtMost(view.length() - 1))
        val top = viewTop + view.totalPaddingTop
        return (firstLine..lastLine).map { line ->
            OverlayLineBounds((layout.getLineStart(line) - start).coerceAtLeast(0),
                top + layout.getLineTop(line), top + layout.getLineBottom(line), source)
        }
    }

    private fun maximumScrollY(): Int {
        val scroll = body ?: return 0
        val contentHeight = scroll.getChildAt(0)?.height ?: 0
        return (contentHeight - (scroll.height - scroll.paddingTop - scroll.paddingBottom)).coerceAtLeast(0)
    }

    private fun isAtBottom(): Boolean {
        val scroll = body ?: return true
        return isOverlayAtBottom(scroll.scrollY, scroll.height - scroll.paddingTop - scroll.paddingBottom,
            scroll.getChildAt(0)?.height ?: 0, dp(8))
    }

    private fun updateLatestAction() {
        val chrome = latestUi?.let { overlayChromeState(it, followingLatest) }
        latestAction?.visibility = when {
            chrome?.latestAction == true -> View.VISIBLE
            // Balance the collapse button so the status stays centered while reading.
            chrome?.expandedControls == true -> View.INVISIBLE
            else -> View.GONE
        }
    }

    fun hide() {
        geometryJob?.cancel()
        geometryJob = null
        cancelPendingScroll()
        if (root != null) context.unregisterComponentCallbacks(configurationCallbacks)
        root?.let { try { wm.removeViewImmediate(it) } catch (_: IllegalArgumentException) { } }
        root = null
        params = null
        geometryState = null
        lastSettingsGeometry = null
        latestUi = null
        lastContent = null
        lastAppearance = null
        pendingViewport = null
        scrollRevision++
        followingLatest = true
        normalHeader = null
        minimizedHeader = null
        minimizedPauseButton = null
        minimizedCloseButton = null
        minimizedRestoreButton = null
        statusText = null
        statusDetail = null
        statusInformation = null
        grip = null
        compactBar = null
        speechHelpButton = null
        speechHelpOpen = false
        controls = null
        controlsViewport = null
        moveHandle = null
        actionsGrid = null
        actionsLayout = null
        canShowOriginal = true
        isTranscription = false
        translatedText = null
        chatContainer = null
        chatRows.clear()
        body = null
        pauseButton = null
        expandButton = null
        modeButton = null
        sourceButton = null
        focusButton = null
        minButton = null
        closeButton = null
        expandedPauseButton = null
        collapseButton = null
        latestAction = null
        buttons.clear()
        buttonStyles.clear()
        controlLabels.clear()
        suggestionBar = null
        suggestionLabel = null
        suggestionCode = null
        suggestionChoices.clear()
    }

    private fun makeCaptionText(sizeSp: Float) = TextView(context).apply {
        textSize = sizeSp
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setLineSpacing(dp(2).toFloat(), 1.05f)
        breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }

    /** Reapply dp/sp values in place so density changes keep the current caption reading anchor. */
    private fun refreshDimensions() {
        val frame = root ?: return
        val container = frame.getChildAt(0) as? LinearLayout ?: return
        (container.foreground as? GradientDrawable)?.setStroke(dp(1), OverlayColors.BORDER)
        minimizedHeader?.layoutParams?.height = dp(OverlayChromeMetrics.MINIMIZED_HEIGHT_DP)
        normalHeader?.minimumHeight = dp(48)
        normalHeader?.setPadding(dp(8), dp(8), dp(8), 0)
        compactBar?.setPadding(dp(6), 0, dp(6), dp(2))
        grip?.layoutParams = LinearLayout.LayoutParams(dp(36), dp(4))
        minimizedHeader?.setPadding(dp(8), 0, dp(8), 0)
        statusText?.apply {
            minimumHeight = dp(36)
            setPaddingRelative(dp(8), 0, dp(8), 0)
            refreshDimensions()
        }
        moveHandle?.layoutParams?.apply { width = dp(48); height = dp(48) }
        moveHandle?.textSize = 12f
        controlsViewport?.getChildAt(0)?.setPadding(dp(8), 0, dp(8), dp(4))
        actionsLayout = null
        for (button in buttons) {
            button.layoutParams?.apply { width = dp(OverlayChromeMetrics.TOUCH_DP); height = dp(OverlayChromeMetrics.TOUCH_DP) }
            button.setPadding(dp(12), dp(12), dp(12), dp(12))
            // CENTER_INSIDE uses drawable intrinsic pixels, which also depend on density.
            (button.tag as? Int)?.let { button.setImageDrawable(context.getDrawable(it)) }
        }
        listOfNotNull(pauseButton, expandButton, minimizedPauseButton, minimizedRestoreButton, minimizedCloseButton)
            .forEach { it.refreshDimensions() }
        for (label in controlLabels.values) {
            val control = label.parent as? LinearLayout ?: continue
            label.textSize = 12f
            control.minimumWidth = dp(OverlayChromeMetrics.TOUCH_DP)
            control.setPadding(0, 0, 0, dp(4))
        }
        (listOfNotNull(statusDetail, statusInformation, suggestionLabel) + suggestionChoices)
            .forEach { it.textSize = 12f }
        statusDetail?.setPadding(0, dp(2), 0, dp(4))
        suggestionChoices.forEach {
            it.minHeight = dp(OverlayChromeMetrics.TOUCH_DP)
        }
        body?.getChildAt(0)?.setPadding(dp(14), dp(3), dp(14), dp(3))
        lastAppearance = null
        buttonStyles.clear()
        latestUi?.let { update(it) }
        frame.requestLayout()
    }

    private fun applyCaptionStyle(view: TextView, color: Int, typeface: Typeface, sizeSp: Float) {
        view.setTextColor(color)
        setTypefaceIfChanged(view, typeface)
        val sizePx = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, sizeSp, context.resources.displayMetrics)
        if (abs(view.textSize - sizePx) > 0.01f) view.textSize = sizeSp
    }

    private fun setTextIfChanged(view: TextView, value: String) {
        if (view.text.toString() != value) view.text = value
    }

    private fun setTypefaceIfChanged(view: TextView, typeface: Typeface) {
        if (view.typeface != typeface) view.typeface = typeface
    }

    private fun makeButton(resId: Int, key: String, onClick: () -> Unit) = ImageButton(context).apply {
        setImageResource(resId)
        tag = resId
        contentDescription = uiStrings()[key]
        tooltipText = contentDescription
        background = flatBackground(Color.TRANSPARENT)
        setColorFilter(Color.WHITE)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        layoutParams = LinearLayout.LayoutParams(dp(OverlayChromeMetrics.TOUCH_DP), dp(OverlayChromeMetrics.TOUCH_DP))
        setOnClickListener { onClick() }
        buttons.add(this)
    }

    private fun setButton(button: ImageButton?, resId: Int, key: String) {
        button ?: return
        if (button.tag != resId) {
            button.setImageResource(resId)
            button.tag = resId
        }
        button.contentDescription = uiStrings()[key]
        button.tooltipText = button.contentDescription
    }

    private fun makeLabeledControl(button: ImageButton, text: String) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        minimumWidth = dp(OverlayChromeMetrics.TOUCH_DP)
        setPadding(0, 0, 0, dp(4))
        layoutParams = LinearLayout.LayoutParams(-2, -2)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        setOnClickListener { if (button.isEnabled) button.performClick() }
        addView(button) // One 48dp accessibility target for icon and label.
        val label = TextView(context).apply {
            this.text = text
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isFocusable = false
        }
        addView(label)
        controlLabels[button] = label
    }

    private fun setControlLabel(button: ImageButton?, text: String) {
        button?.let { controlLabels[it] }?.let { setTextIfChanged(it, text) }
    }

    private fun applyButtonStyle(button: ImageButton, color: Int, selected: Boolean) {
        val style = color to selected
        if (buttonStyles[button] == style) return
        button.setColorFilter(if (selected) OverlayColors.ON_MINT else color)
        val background = flatBackground(if (selected) OverlayColors.MINT else Color.TRANSPARENT)
            .apply { cornerRadius = dp(14).toFloat() }
        button.background = RippleDrawable(android.content.res.ColorStateList.valueOf(0x32FFFFFF),
            background, flatBackground(Color.WHITE).apply { cornerRadius = dp(14).toFloat() })
        if (button === expandedPauseButton) {
            button.layoutParams.width = dp(64)
        }
        buttonStyles[button] = style
    }

    private fun createLanguageSuggestionBar(): LinearLayout {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        suggestionLabel = TextView(context).apply {
            textSize = 12f
            minLines = 1
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
        val choices = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun choice(label: String, description: String, action: (String) -> Unit) = TextView(context).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            minHeight = dp(OverlayChromeMetrics.TOUCH_DP)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setTextColor(Color.WHITE)
            contentDescription = description
            isFocusable = true
            setOnClickListener { suggestionCode?.let(action) }
            suggestionChoices.add(this)
        }
        bar.addView(suggestionLabel)
        choices.addView(choice("변경·앱 열기", "추천 음성 언어로 변경하고 현재 번역 종료 후 앱 열기. 앱에서 번역을 다시 시작해야 합니다.", onAcceptLanguageSuggestion))
        choices.addView(choice("유지", "기존 음성 언어 유지", onDismissLanguageSuggestion))
        bar.addView(choices)
        suggestionBar = bar
        return bar
    }

    /** Only reparent controls when their available column count or actual capabilities change. */
    private fun arrangeActions(widthPx: Int) {
        val parent = actionsGrid ?: return
        val columns = actionColumns(widthPx)
        val layoutKey = columns to canShowOriginal
        if (actionsLayout == layoutKey) return
        actionsLayout = layoutKey
        val groups = listOf(
            listOfNotNull(minButton, expandedPauseButton, closeButton),
            listOfNotNull(sourceButton.takeIf { canShowOriginal }, focusButton, modeButton)
        )
        parent.removeAllViews()
        for (group in groups.flatMap { it.chunked(columns) }) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
            }
            for (button in group) {
                val cell = controlLabels[button]?.parent as? LinearLayout ?: continue
                (cell.parent as? LinearLayout)?.removeView(cell)
                row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
            }
            parent.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun actionColumns(widthPx: Int): Int = overlayActionColumns(
        (widthPx / density).roundToInt() - 16, 6,
        context.resources.configuration.fontScale
    )

    private fun dp(value: Int): Int = (value * density).roundToInt()
    private fun withAlpha(color: Int, alpha: Int): Int = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    private fun flatBackground(color: Int) = GradientDrawable().apply {
        setColor(color)
    }

    private fun usableBounds(): OverlayBounds {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.maximumWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val bounds = metrics.bounds
            return OverlayBounds(insets.left, insets.top, bounds.width() - insets.right, bounds.height() - insets.bottom)
        }
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        fun systemDimension(name: String): Int {
            val id = context.resources.getIdentifier(name, "dimen", "android")
            return if (id != 0) context.resources.getDimensionPixelSize(id) else 0
        }
        val navigation = systemDimension("navigation_bar_height")
        return OverlayBounds(0, systemDimension("status_bar_height"),
            metrics.widthPixels - if (metrics.widthPixels > metrics.heightPixels) navigation else 0,
            metrics.heightPixels - navigation)
    }

    private val minimumWidth get() = dp(maxOf(CaptionSettings.MIN_OVERLAY_WIDTH_DP, 220))
    private val minimumHeight get() = dp(maxOf(CaptionSettings.MIN_OVERLAY_HEIGHT_DP, 108))

    private fun normalDisplayGeometry(): OverlayGeometry? = geometryState?.display(
        usableBounds(), minimumWidth, minimumHeight)

    private val minimizedWidth: Int?
        get() = if (latestUi?.minimized == true) dp(304) else null

    private fun expandedHeight(): Int? {
        val ui = latestUi ?: return null
        val baseHeight = overlayExpandedMinHeightDp(ui) ?: when {
            ui.minimized -> return null
            speechHelpOpen || overlayNoticeDetail(ui) != null -> 208
            showsOverlayNotice(ui) -> 168
            else -> 140
        }
        val fontGrowth = (context.resources.configuration.fontScale - 1f).coerceAtLeast(0f)
        if (!ui.controlsExpanded) {
            // Reserve room for both caption lines or a wrapping hint above the fixed action row.
            return dp(baseHeight + (fontGrowth * 100f).roundToInt())
        }
        val width = normalDisplayGeometry()?.width ?: return dp(baseHeight)
        val columns = actionColumns(width)
        val extraRows = (2 / columns) + (if (canShowOriginal) 2 else 1) / columns + 1
        val details = if (overlayNoticeDetail(ui) != null || !ui.information.isNullOrBlank()) 40 else 0
        val fontExtra = (fontGrowth * 64f).roundToInt()
        return dp(baseHeight + extraRows * 74 + details + fontExtra)
    }
    private fun displayGeometry(): OverlayGeometry? = geometryState?.display(
        usableBounds(), minimumWidth, minimumHeight,
        minimizedHeight = if (latestUi?.minimized == true) dp(OverlayChromeMetrics.MINIMIZED_HEIGHT_DP) else null,
        expandedMinHeight = expandedHeight(), minimizedWidth = minimizedWidth)

    private fun clampWindow() {
        val view = root ?: return
        val lp = params ?: return
        val display = displayGeometry() ?: return
        if (latestUi?.minimized != true) arrangeActions(display.width)
        lp.x = display.x
        lp.y = display.y
        lp.width = display.width
        lp.height = display.height
        try { wm.updateViewLayout(view, lp) } catch (_: IllegalArgumentException) { }
    }

    private fun persistGeometry() {
        val geometry = geometryState?.preference ?: return
        scope.launch {
            settingsRepository.update {
                it.copy(overlayX = geometry.x, overlayY = geometry.y,
                    overlayWidthDp = geometry.widthDp, overlayHeightDp = geometry.heightDp)
            }
        }
    }

    private fun resizeBy(delta: Int) {
        val normal = normalDisplayGeometry() ?: return
        preserveViewport()
        geometryState?.resizeTo(normal.width + delta, normal.height + delta,
            usableBounds(), minimumWidth, minimumHeight)
        clampWindow()
        restoreViewportAfterLayout()
        persistGeometry()
    }

    private fun moveBy(dx: Int, dy: Int) {
        geometryState?.moveBy(dx, dy, usableBounds(), minimumWidth, minimumHeight,
            minimizedHeight = if (latestUi?.minimized == true) dp(OverlayChromeMetrics.MINIMIZED_HEIGHT_DP) else null,
            expandedMinHeight = expandedHeight(), minimizedWidth = minimizedWidth) ?: return
        clampWindow()
        persistGeometry()
    }

    private fun moveTo(x: Int, y: Int) {
        geometryState?.moveTo(x, y, usableBounds(), minimumWidth, minimumHeight,
            minimizedHeight = if (latestUi?.minimized == true) dp(OverlayChromeMetrics.MINIMIZED_HEIGHT_DP) else null,
            expandedMinHeight = expandedHeight(), minimizedWidth = minimizedWidth)
        clampWindow()
    }

    private inner class DragTouchListener(private val performClickOnTap: Boolean = false) : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var moved = false
        private val touchSlop get() = ViewConfiguration.get(context).scaledTouchSlop
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            val lp = params ?: return false
            if (root == null) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).roundToInt()
                    val dy = (event.rawY - touchY).roundToInt()
                    if (!moved && abs(dx) <= touchSlop && abs(dy) <= touchSlop) return true
                    moved = true
                    if (!performClickOnTap) moveTo(startX + dx, startY + dy)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moved && !performClickOnTap) persistGeometry()
                    if (!moved && event.actionMasked == MotionEvent.ACTION_UP && performClickOnTap &&
                        abs(event.rawX - touchX) <= touchSlop && abs(event.rawY - touchY) <= touchSlop) {
                        v.performClick()
                    }
                    moved = false
                    return true
                }
            }
            return false
        }
    }

    private inner class ResizeTouchListener : View.OnTouchListener {
        private var startW = 0
        private var startH = 0
        private var touchX = 0f
        private var touchY = 0f
        private var resized = false
        private val touchSlop get() = ViewConfiguration.get(context).scaledTouchSlop
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (params == null) return false
            if (root == null || latestUi?.minimized == true) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val normal = normalDisplayGeometry() ?: return false
                    startW = normal.width
                    // Expanded controls temporarily enlarge lp.height; resize from fitted normal size.
                    startH = normal.height
                    touchX = event.rawX
                    touchY = event.rawY
                    resized = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).roundToInt()
                    val dy = (event.rawY - touchY).roundToInt()
                    if (!resized && abs(dx) <= touchSlop && abs(dy) <= touchSlop) return true
                    resized = true
                    preserveViewport()
                    geometryState?.resizeTo(startW + dx, startH + dy,
                        usableBounds(), minimumWidth, minimumHeight)
                    clampWindow()
                    restoreViewportAfterLayout()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (resized) persistGeometry() else v.performClick()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (resized) persistGeometry()
                    resized = false
                    return true
                }
            }
            return false
        }
    }
}

private fun overlayWindowContext(context: Context): Context {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return context
    // The caller is a service: getDisplay() requires a display-associated context.
    val display = (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
        .getDisplay(Display.DEFAULT_DISPLAY) ?: return context
    return context.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
}
