package com.charles.livecaptionn.comic

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.charles.livecaptionn.R
import com.charles.livecaptionn.overlay.OverlayColors
import kotlin.math.abs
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
)

/** The only touchable window. Keep it small so the reader can still pan and zoom. */
internal class ComicControls(
    context: Context,
    toggle: () -> Unit,
    retry: () -> Unit,
    end: () -> Unit,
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
    private val stacked = ui.resources.configuration.fontScale >= 1.3f || area.x < dp(232)
    private val params = LayoutParams(
        minOf(area.x, dp(if (stacked) 208 else 232)), LayoutParams.WRAP_CONTENT,
        LayoutParams.TYPE_APPLICATION_OVERLAY, LayoutParams.FLAG_NOT_FOCUSABLE or
            LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = area.x - width - dp(8)
        y = dp(16)
    }
    private val root = ScrollView(ui).apply { setBackgroundColor(OverlayColors.MIDNIGHT) }
    private val column = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
    private val timer = action("") {
        expanded = !expanded
        showMenu()
    }
    private val pauseButton = action("일시정지", toggle).apply {
        setBackgroundColor(OverlayColors.CARD)
        setTextColor(OverlayColors.MINT)
    }
    private val refreshButton = action("다시 번역", retry)
    private val stopButton = action("공유 종료", end).apply { setTextColor(OverlayColors.ERROR) }
    private val notice = label().apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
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
    }.apply { visibility = View.GONE }
    private val countdown = label()
    private val menu = row(refreshButton, stopButton)
    private var expanded = false
    private var attached = false
    private var closed = false
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private val slop = ViewConfiguration.get(ui).scaledTouchSlop

    init {
        root.addView(column)
        column.addView(row(timer, pauseButton))
        column.addView(notice)
        column.addView(countdown)
        column.addView(menu)
        column.addView(readButton)
        column.addView(transcript)
        timer.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    view.parent.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > slop || abs(dy) > slop) dragging = true
                    if (dragging) {
                        val sign = if (root.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1 else 1
                        place(startX + sign * dx.roundToInt(), startY + dy.roundToInt())
                    }
                }
                MotionEvent.ACTION_UP -> if (!dragging) view.performClick()
            }
            true
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place(params.x, params.y) }
        showMenu()
    }

    private fun label() = TextView(ui).apply {
        gravity = Gravity.CENTER
        textSize = 13f
        setTextColor(OverlayColors.SUBTLE)
        setPadding(dp(6), dp(4), dp(6), dp(4))
    }

    private fun action(title: String, click: () -> Unit) = Button(ui).apply {
        setBackgroundColor(OverlayColors.MIDNIGHT)
        setTextColor(Color.WHITE)
        textSize = 14f
        isAllCaps = false
        text = title
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        gravity = Gravity.CENTER
        setPadding(dp(4), dp(4), dp(4), dp(4))
        setOnClickListener { click() }
    }

    private fun row(first: Button, second: Button) = LinearLayout(ui).apply {
        orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for (button in listOf(first, second)) {
            addView(button, if (stacked) LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                else LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun place(x: Int, y: Int) {
        val left = x.coerceIn(0, (area.x - params.width).coerceAtLeast(0))
        val top = y.coerceIn(0, (area.y - root.height).coerceAtLeast(0))
        if (left == params.x && top == params.y) return
        params.x = left
        params.y = top
        if (attached && !closed) windows.updateViewLayout(root, params)
    }

    // A touch-through overlay cannot be read with TalkBack. Expose the complete
    // translations on demand here, only for the current page and never in a notification.
    fun setDialogue(blocks: List<ComicBlock>) {
        val text = blocks.joinToString("\n\n") { it.text }
        if (transcript.text.toString() == text) return
        transcript.text = text
        if (text.isEmpty()) {
            transcript.visibility = View.GONE
            root.scrollTo(0, 0)
        }
        readButton.visibility = if (expanded && text.isNotEmpty()) View.VISIBLE else View.GONE
        readButtonLabel()
    }

    private fun readButtonLabel() {
        readButton.text = if (transcript.visibility == View.VISIBLE) "전체 번역 접기" else "전체 번역 보기"
    }

    private fun showMenu() {
        if (!expanded) transcript.visibility = View.GONE
        readButton.visibility = if (expanded && transcript.text.isNotEmpty()) View.VISIBLE else View.GONE
        readButtonLabel()
        countdown.visibility = if (expanded) View.VISIBLE else View.GONE
        menu.visibility = countdown.visibility
        val arrow = if (expanded) R.drawable.ic_overlay_collapse else R.drawable.ic_overlay_expand
        timer.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, arrow, 0)
        timer.hint = if (expanded) "메뉴 접기" else "메뉴 펼치기"
        timer.contentDescription = "${timer.text}, ${timer.hint}. 끌어서 이동"
    }

    fun render(state: ComicControlState) {
        if (closed) return
        val elapsed = "사용 " + comicTime(state.used)
        if (timer.text.toString() != elapsed) {
            timer.text = elapsed
            timer.contentDescription = "$elapsed, ${timer.hint}. 끌어서 이동"
        }
        val left = "공유 종료까지 " + comicTime(state.remaining + 999L)
        if (countdown.text.toString() != left) countdown.text = left
        val action = if (state.paused) "번역 시작" else "일시정지"
        if (pauseButton.text.toString() != action) pauseButton.text = action
        pauseButton.isEnabled = !state.blocked
        refreshButton.isEnabled = !state.busy && !state.paused && !state.limited && !state.blocked
        pauseButton.alpha = if (pauseButton.isEnabled) 1f else 0.55f
        refreshButton.alpha = if (refreshButton.isEnabled) 1f else 0.55f
        val message = when {
            state.blocked -> "공유를 종료하고 앱에서 인증을 확인해 주세요."
            state.paused -> "일시정지 · 화면 공유 유지 중"
            state.limited -> "요청이 많아요. 잠시 기다려 주세요."
            state.pageNotice.isNotEmpty() -> state.pageNotice
            state.failed -> "번역이 끊겼어요. 다시 번역을 눌러 주세요."
            else -> ""
        }
        if (notice.text.toString() != message) {
            notice.text = message
            notice.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
            if (state.blocked || state.failed && !state.limited && !state.paused) {
                expanded = true
                showMenu()
            }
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

    fun hide() { root.visibility = View.INVISIBLE }

    fun close() {
        if (closed) return
        closed = true
        setDialogue(emptyList())
        if (attached) {
            attached = false
            windows.removeViewImmediate(root)
        }
    }
}
