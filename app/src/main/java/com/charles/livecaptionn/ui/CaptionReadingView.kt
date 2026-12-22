package com.charles.livecaptionn.ui

import android.content.Context
import android.graphics.Typeface
import com.charles.livecaptionn.overlay.correctionStyledCaption
import android.graphics.text.LineBreaker
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.charles.livecaptionn.overlay.OverlayCaptionMessage
import com.charles.livecaptionn.overlay.OverlayLineBounds
import com.charles.livecaptionn.overlay.OverlayRowBounds
import com.charles.livecaptionn.overlay.measureCaptionDraw
import com.charles.livecaptionn.overlay.revisesLiveTail

/** Native text layouts expose character offsets, preserving the reading line across reflow. */
internal class CaptionReadingView(context: Context, private val reader: CaptionReadingState) : ScrollView(context) {
    private data class Row(val id: Long, val container: LinearLayout, val translation: TextView, val source: TextView)
    private data class Content(val messages: List<OverlayCaptionMessage>, val showOriginal: Boolean,
        val sizeSp: Float, val foreground: Int, val secondary: Int, val correctionColor: Int,
        val focusReading: Boolean, val recent: Boolean)

    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }
    private val rows = mutableListOf<Row>()
    private var content: Content? = null
    private var previousWidthSpec = -1
    private var previousHeightSpec = -1
    private var bounds = emptyList<OverlayRowBounds>()
    private var pendingRestore = reader.position != null
    private var layingOut = false
    private var horizontalInset = dp(16)
    var onFollowingChanged: (Boolean) -> Unit = {}

    init {
        isFillViewport = false
        clipToPadding = true
        isSaveEnabled = false // Compose saves the character anchor, not ScrollView's pixel offset.
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        contentDescription = "자막. 스크롤하여 이전 자막 읽기"
    }

    fun render(messages: List<OverlayCaptionMessage>, showOriginal: Boolean, sizeSp: Float, foreground: Int,
        secondary: Int, correctionColor: Int, focusReading: Boolean = false, recent: Boolean = true) {
        val next = Content(messages, showOriginal, sizeSp, foreground, secondary, correctionColor, focusReading, recent)
        val before = content
        if (next == before) return // Recognition/status-only emissions never move the reader.
        preserve()
        // The first render after recreation must restore its saved anchor, including while following.
        reader.contentChanged(content?.let { it.messages.lastOrNull() != messages.lastOrNull() }
            ?: (reader.position == null))
        content = next
        if (before != null && messages.revisesLiveTail(before.messages) && before.copy(messages = messages) == next) {
            // Keep the history attached and let the next layout restore one scroll anchor.
            val latest = rows.last().translation
            latest.text = messages.last().translatedText
            latest.measureCaptionDraw(messages.last())
            pendingRestore = true
            requestLayout()
            return
        }
        // Fill only short recent captions. Long text keeps its natural height and scroll anchors.
        isFillViewport = recent
        column.gravity = if (recent) Gravity.CENTER_VERTICAL else Gravity.TOP
        val alignment = if (recent) Gravity.CENTER_HORIZONTAL else Gravity.START
        val retained = rows.associateBy { it.id }
        column.removeAllViews()
        rows.clear()
        messages.forEachIndexed { index, message ->
            val row = retained[message.id] ?: newRow(message.id)
            val current = recent && index == messages.lastIndex
            val previous = recent && !current
            row.translation.gravity = alignment
            row.source.gravity = alignment
            row.translation.text = correctionStyledCaption(message.translatedText,
                message.correctionRanges, message.correctionHighlightUntilMs, correctionColor)
            row.translation.textSize = if (previous) (sizeSp * 0.85f).coerceAtLeast(14f) else sizeSp
            row.translation.typeface = when {
                current -> Typeface.DEFAULT_BOLD
                previous -> Typeface.DEFAULT
                else -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            row.translation.breakStrategy = if (focusReading) LineBreaker.BREAK_STRATEGY_BALANCED
                else LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
            row.translation.setLineSpacing(dp(if (focusReading) 5 else 4).toFloat(), 1f)
            row.translation.setTextColor(if (previous) secondary else foreground)
            row.source.text = message.originalText
            row.source.textSize = (sizeSp * 0.8f).coerceAtLeast(12f)
            row.source.setTextColor(secondary)
            row.source.visibility = if (showOriginal && !previous && message.originalText.isNotBlank() &&
                !message.originalText.trim().equals(message.translatedText.trim(), ignoreCase = true)) View.VISIBLE else View.GONE
            row.container.setPadding(0, 0, 0, if (index == messages.lastIndex) 0 else dp(16))
            rows += row
            column.addView(row.container)
        }
        rows.lastOrNull()?.translation?.measureCaptionDraw(messages.lastOrNull())
        pendingRestore = true
        requestLayout()
    }

    fun showLatest() {
        reader.requestLatest()
        pendingRestore = true
        requestLayout()
    }

    private fun newRow(id: Long): Row {
        fun text() = TextView(context).apply {
            includeFontPadding = false
            setLineSpacing(dp(4).toFloat(), 1f)
            breakStrategy = LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        val translation = text()
        val source = text().apply { setPadding(0, dp(6), 0, 0) }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(translation, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(source, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        return Row(id, container, translation, source)
    }

    private fun preserve() {
        if (!pendingRestore && bounds.isNotEmpty()) reader.capture(scrollY, bounds)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availableWidthDp = (View.MeasureSpec.getSize(widthMeasureSpec) / resources.displayMetrics.density)
        val nextInset = dp(if (availableWidthDp < 360f) 8 else 16)
        if (nextInset != horizontalInset) {
            preserve()
            horizontalInset = nextInset
            column.setPadding(horizontalInset, dp(12), horizontalInset, dp(12))
            pendingRestore = true
        }
        if (previousWidthSpec != widthMeasureSpec || previousHeightSpec != heightMeasureSpec) {
            preserve()
            pendingRestore = true
            previousWidthSpec = widthMeasureSpec
            previousHeightSpec = heightMeasureSpec
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        layingOut = true
        super.onLayout(changed, l, t, r, b)
        bounds = rows.mapIndexed { index, row ->
            val top = column.top + row.container.top
            val lines = lines(row.translation, top + row.translation.top, false) +
                if (row.source.visibility == View.VISIBLE) lines(row.source, top + row.source.top, true) else emptyList()
            OverlayRowBounds(row.id, lines.firstOrNull()?.top ?: top, top + row.container.height, lines,
                liveTranslation = content?.messages?.getOrNull(index)?.liveTranslation == true)
        }
        if (pendingRestore && height > 0) {
            scrollTo(0, reader.restore(bounds, maximumY(), height - paddingTop - paddingBottom))
            pendingRestore = false
        }
        layingOut = false
        onFollowingChanged(reader.followingLatest)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (!layingOut && !pendingRestore) {
            reader.userScrolled(t, bounds, maximumY())
            onFollowingChanged(reader.followingLatest)
        }
    }

    private fun lines(view: TextView, top: Int, source: Boolean): List<OverlayLineBounds> {
        val layout = view.layout ?: return emptyList()
        return (0 until layout.lineCount).map { index ->
            OverlayLineBounds(layout.getLineStart(index), top + view.totalPaddingTop + layout.getLineTop(index),
                top + view.totalPaddingTop + layout.getLineBottom(index), source)
        }
    }

    private fun maximumY() = (column.height - (height - paddingTop - paddingBottom)).coerceAtLeast(0)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
