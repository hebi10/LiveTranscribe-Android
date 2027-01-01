package com.charles.livecaptionn.comic

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.charles.livecaptionn.R
import com.charles.livecaptionn.overlay.BubbleBounds
import com.charles.livecaptionn.overlay.BubbleDragListener
import com.charles.livecaptionn.overlay.OverlayBounds
import com.charles.livecaptionn.overlay.OverlayChromeMetrics
import com.charles.livecaptionn.overlay.OverlayColors
import com.charles.livecaptionn.overlay.enableBubbleMoves
import com.charles.livecaptionn.overlay.styleBubble
import com.charles.livecaptionn.settings.BubbleSide
import kotlin.math.roundToInt

internal data class ComicControlState(
    val used: Long,
    val remaining: Long,
    val paused: Boolean = false,
    val busy: Boolean = false,
    val limited: Boolean = false,
    val failed: Boolean = false,
    val blocked: Boolean = false,
    val pageNotice: String = "",
    val balance: String? = null,
)

/** The only touchable window. Keep it small so the reader can still pan and zoom. */
internal class ComicControls(
    context: Context,
    toggle: () -> Unit,
    retry: () -> Unit,
    end: () -> Unit,
    selectArea: () -> Unit,
    private val original: (Boolean) -> Unit,
) {
    private val display = checkNotNull(context.getSystemService(DisplayManager::class.java)
        ?.getDisplay(Display.DEFAULT_DISPLAY))
    private val ui = if (Build.VERSION.SDK_INT >= 30) {
        context.createDisplayContext(display).createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    } else context
    private val windows = checkNotNull(ui.getSystemService(WindowManager::class.java))
    private val screen = Point().apply {
        if (Build.VERSION.SDK_INT >= 30) {
            val area = windows.maximumWindowMetrics.bounds
            set(area.width(), area.height())
        } else {
            @Suppress("DEPRECATION")
            display.getRealSize(this)
        }
    }
    private val area = Point(screen).apply {
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = windows.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            offset(-bars.left - bars.right, -bars.top - bars.bottom)
        } else {
            @Suppress("DEPRECATION")
            display.getSize(this)
        }
    }
    private fun dp(value: Int) = (value * ui.resources.displayMetrics.density).roundToInt()
    private val size = dp(OverlayChromeMetrics.TOUCH_DP)
    private val range = BubbleBounds(OverlayBounds(0, 0, area.x, area.y), size, dp(8))
    private val panelWidth = minOf(dp(240), range.x(BubbleSide.RIGHT) - range.x(BubbleSide.LEFT) + size)
    private val stacked = ui.resources.configuration.fontScale >= 1.3f || panelWidth < dp(232)
    private var expanded = false
    private var attention = false
    private var side = BubbleSide.RIGHT
    private var anchor = range.clampY(dp(16))
    private val params = LayoutParams(
        size, LayoutParams.WRAP_CONTENT,
        LayoutParams.TYPE_APPLICATION_OVERLAY, LayoutParams.FLAG_NOT_FOCUSABLE or
            LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        x = range.x(side)
        y = anchor
    }
    private val root = LinearLayout(ui).apply {
        orientation = LinearLayout.VERTICAL
        clipToOutline = true
    }
    private val panel = GradientDrawable().apply {
        setColor(OverlayColors.MIDNIGHT)
        setStroke(dp(1), OverlayColors.BORDER)
        cornerRadius = dp(16).toFloat()
    }
    private val column = LinearLayout(ui).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(5), dp(4), dp(5), dp(4))
    }
    private val indicator = GradientDrawable()
    private val drag = BubbleDragListener(
        bounds = { range },
        position = { view ->
            val xy = IntArray(2).also { view.getLocationInWindow(it) }
            Point(params.x + xy[0], params.y + xy[1])
        },
        move = ::moveBubble,
        dock = ::dockBubble,
        restore = ::showMenu,
    )
    private val bubble = ImageButton(ui).apply {
        styleBubble(indicator)
        enableBubbleMoves({ range }, { side to anchor }, ::dockBubble)
        setOnTouchListener(drag)
        setOnClickListener {
            expanded = !expanded
            showMenu()
        }
    }
    private val timer = label().apply {
        textSize = 15f
        setTextColor(Color.WHITE)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(0, 0, 0, 0)
    }
    private val pauseButton = action("일시정지", OverlayColors.MINT, OverlayColors.ON_MINT, toggle)
    private var originalShown = false
    private var canCompare = false
    private val refreshButton = action("다시 번역") {
        collapseForCapture()
        resetOriginal()
        retry()
    }
    private val areaButton = action("영역 다시 읽기") {
        collapseForCapture()
        resetOriginal()
        selectArea()
    }
    private val originalButton = action("원문 보기") {
        originalShown = !originalShown
        original(originalShown)
        originalLabel()
    }
    private fun originalLabel() {
        originalButton.text = if (originalShown) "번역 보기" else "원문 보기"
    }
    private fun resetOriginal() {
        if (!originalShown) return
        originalShown = false
        originalLabel()
        original(false)
    }
    private val stopButton = action("공유 종료", 0x24FF938C, OverlayColors.ERROR, end)
    private val notice = label().apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val rereadHint = label().apply {
        text = "빠진 말풍선은 ‘영역 다시 읽기’로 선택하세요. 언어가 틀리면 홈에서 원문 언어를 직접 고르세요."
        visibility = View.GONE
    }
    private val transcript = label().apply {
        gravity = Gravity.START
        textSize = 16f
        setTextColor(Color.WHITE)
        visibility = View.GONE
    }
    private val readButton = action("전체 번역 보기") {
        transcript.visibility = if (transcript.isShown) View.GONE else View.VISIBLE
        readButtonLabel()
    }
    private val countdown = label().apply {
        textSize = 12f
        if (!stacked) setPadding(0, 0, 0, 0)
    }
    private val times = LinearLayout(ui).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(timer)
        if (!stacked) addView(countdown)
    }
    private val header = LinearLayout(ui).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
        addView(bubble, LinearLayout.LayoutParams(size, size))
    }
    // Only the menu scrolls. The same button stays under the finger on either edge.
    private val sheet = object : ScrollView(ui) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val room = maxOf(anchor, area.y - anchor - size)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(
                minOf(room, MeasureSpec.getSize(heightMeasureSpec)), MeasureSpec.AT_MOST))
        }
    }
    private val reading = row(originalButton, readButton)
    private var attached = false
    private var selector: ComicRegionSelector? = null
    private var closed = false
    private var paused = false

    init {
        root.addView(header, LinearLayout.LayoutParams(-1, size))
        root.addView(sheet, LinearLayout.LayoutParams(-1, -2))
        sheet.addView(column)
        if (stacked) column.addView(countdown)
        column.addView(notice)
        column.addView(row(pauseButton, stopButton))
        column.addView(row(refreshButton, areaButton))
        column.addView(rereadHint)
        column.addView(reading)
        column.addView(transcript)
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!drag.moving) place()
        }
        showMenu()
    }

    private fun label() = TextView(ui).apply {
        gravity = Gravity.CENTER
        textSize = 13f
        setTextColor(OverlayColors.SUBTLE)
        setPadding(dp(6), dp(4), dp(6), dp(4))
    }

    private fun action(
        title: String,
        fill: Int = OverlayColors.CARD,
        ink: Int = Color.WHITE,
        click: () -> Unit,
    ) = Button(ui, null, 0).apply {
        val shape = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(fill)
        }
        background = RippleDrawable(ColorStateList.valueOf(0x38FFFFFF), InsetDrawable(shape, dp(3)), null)
        setTextColor(ink)
        textSize = 14f
        isAllCaps = false
        text = title
        minimumWidth = size
        minimumHeight = size
        gravity = Gravity.CENTER
        setPadding(dp(5), dp(4), dp(5), dp(4))
        setOnClickListener { click() }
    }

    private fun row(first: Button, second: Button) = LinearLayout(ui).apply {
        isBaselineAligned = false
        orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for (button in listOf(first, second)) {
            addView(button, if (stacked) LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                else LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun moveBubble(x: Int, y: Int) {
        if (sheet.visibility == View.VISIBLE) {
            sheet.visibility = View.GONE
            times.visibility = View.GONE
            root.background = null
            updateBubble(open = false)
        }
        positionWindow(x, y, size)
    }

    private fun dockBubble(target: BubbleSide, y: Int) {
        side = target
        anchor = y
        expanded = false
        showMenu()
    }

    private fun place() {
        val width = if (expanded) panelWidth else size
        val x = if (side == BubbleSide.RIGHT) range.x(side) + size - width else range.x(side)
        val above = root.getChildAt(0) === sheet
        val y = if (expanded && above) (anchor - sheet.measuredHeight).coerceAtLeast(0) else anchor
        positionWindow(x, y, width)
    }

    private fun positionWindow(x: Int, y: Int, width: Int) {
        if (x == params.x && y == params.y && width == params.width) return
        params.x = x
        params.y = y
        params.width = width
        if (attached && !closed) windows.updateViewLayout(root, params)
    }

    // A touch-through overlay cannot be read with TalkBack. Expose the complete
    // translations on demand here, only for the current page and never in a notification.
    fun setDialogue(blocks: List<ComicBlock>) {
        val text = blocks.joinToString("\n\n") { it.text }
        if (transcript.text.toString() == text) return
        transcript.text = text
        updateComparison()
        if (text.isEmpty()) {
            transcript.visibility = View.GONE
            sheet.scrollTo(0, 0)
            originalShown = false
            originalLabel()
        }
        reading.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
        readButtonLabel()
    }

    private fun readButtonLabel() {
        readButton.text = if (transcript.visibility == View.VISIBLE) "전체 번역 접기" else "전체 번역 보기"
    }

    private fun updateComparison() {
        originalButton.isEnabled = canCompare && transcript.text.isNotEmpty()
        originalButton.alpha = if (originalButton.isEnabled) 1f else 0.55f
    }

    private fun updateBubble(open: Boolean) {
        bubble.contentDescription = if (open) "만화 번역 메뉴 닫기" else "만화 번역 메뉴 열기"
        bubble.setImageResource(when {
            open -> R.drawable.ic_overlay_close
            paused -> R.drawable.ic_overlay_pause
            attention -> android.R.drawable.ic_dialog_alert
            else -> R.drawable.ic_overlay_source
        })
    }

    private fun collapseForCapture() {
        if (!expanded) return
        expanded = false
        showMenu()
    }

    private fun showMenu() {
        if (closed || drag.moving) return
        val visibility = if (expanded) View.VISIBLE else View.GONE
        root.background = if (expanded) panel else null
        val rtl = ui.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val index = if ((side == BubbleSide.RIGHT) != rtl) 0 else 1
        if (header.indexOfChild(times) != index) {
            header.removeView(times)
            header.addView(times, index, LinearLayout.LayoutParams(0, -1, 1f))
        }
        times.visibility = visibility
        val above = anchor > area.y - anchor - size
        if ((root.getChildAt(0) === sheet) != above) {
            root.removeView(sheet)
            root.addView(sheet, if (above) 0 else 1)
        }
        sheet.visibility = visibility
        sheet.scrollTo(0, 0)
        if (!expanded) transcript.visibility = View.GONE
        reading.visibility = if (transcript.text.isNotEmpty()) View.VISIBLE else View.GONE
        readButtonLabel()
        updateBubble(expanded)
        if (expanded && above) {
            // Resolve the first frame before widening the window at its lower edge.
            sheet.measure(View.MeasureSpec.makeMeasureSpec(panelWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(anchor, View.MeasureSpec.AT_MOST))
        }
        place()
    }

    fun render(state: ComicControlState) {
        if (closed) return
        val elapsed = state.balance ?: ("사용 " + comicTime(state.used))
        if (timer.text.toString() != elapsed) timer.text = elapsed
        // Status changes never change the menu or the user's scroll position.
        val issue = state.blocked || state.failed || state.limited || state.pageNotice.isNotEmpty()
        if (paused != state.paused || attention != issue) {
            paused = state.paused
            attention = issue
            updateBubble(expanded && !drag.moving)
        }
        val left = "공유 종료까지 " + comicTime(state.remaining + 999L)
        if (countdown.text.toString() != left) countdown.text = left
        val action = if (state.paused) "번역 시작" else "일시정지"
        if (pauseButton.text.toString() != action) pauseButton.text = action
        pauseButton.isEnabled = !state.blocked
        refreshButton.isEnabled = !state.busy && !state.paused && !state.limited && !state.blocked
        areaButton.isEnabled = refreshButton.isEnabled
        rereadHint.visibility = if (areaButton.isEnabled && state.pageNotice.isNotEmpty())
            View.VISIBLE else View.GONE
        canCompare = !state.busy && !state.blocked && !state.paused
        updateComparison()
        areaButton.alpha = if (areaButton.isEnabled) 1f else 0.55f
        val refreshText = if (state.pageNotice.isNotEmpty() && transcript.text.isNotEmpty())
            "누락만 다시 읽기" else "다시 번역"
        if (refreshButton.text != refreshText) refreshButton.text = refreshText
        pauseButton.alpha = if (pauseButton.isEnabled) 1f else 0.55f
        refreshButton.alpha = if (refreshButton.isEnabled) 1f else 0.55f
        val message = when {
            state.blocked -> "번역 서버에서 요청을 거부했습니다. 공유를 종료한 뒤 다시 시도해 주세요."
            state.paused -> "일시정지 · 화면 공유 유지 중"
            state.limited -> "요청이 많아요. 잠시 기다려 주세요."
            state.pageNotice.isNotEmpty() -> state.pageNotice
            state.failed -> "번역이 끊겼어요. 다시 번역을 눌러 주세요."
            else -> ""
        }
        indicator.setColor(when {
            attention -> OverlayColors.ERROR
            state.paused -> OverlayColors.SUBTLE
            else -> OverlayColors.MINT
        })
        if (notice.text.toString() != message) {
            notice.text = message
            notice.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
            // The menu exposes the clocks. Avoid a TalkBack announcement on every timer tick.
            androidx.core.view.ViewCompat.setStateDescription(bubble, message.ifBlank { null })
        }
        if (!attached) {
            windows.addView(root, params)
            attached = true
        }
        root.visibility = View.VISIBLE
    }

    /** A captured display can contain our own window. Mask its actual screen position. */
    fun bounds(width: Int, height: Int): List<Rect> {
        if (!attached || !root.isShown || root.width == 0) return emptyList()
        val xy = IntArray(2)
        root.getLocationOnScreen(xy)
        val box = ComicBox(xy[0], xy[1], xy[0] + root.width, xy[1] + root.height)
            .project(screen.x, screen.y, width, height) ?: return emptyList()
        return listOf(Rect(box.left, box.top, box.right, box.bottom))
    }

    fun hide() {
        root.visibility = View.INVISIBLE
        drag.cancel()
    }

    fun selectRegion(finish: (ComicBox?) -> Unit) {
        hide()
        selector = ComicRegionSelector(ui, windows) {
            cancelSelection()
            finish(it)
        }.also { it.show() }
    }

    fun cancelSelection() {
        selector?.close()
        selector = null
    }

    fun close() {
        if (closed) return
        closed = true
        drag.cancel()
        cancelSelection()
        setDialogue(emptyList())
        if (attached) {
            attached = false
            windows.removeViewImmediate(root)
        }
    }
}
