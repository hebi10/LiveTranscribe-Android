package com.charles.livecaptionn.comic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.charles.livecaptionn.overlay.OverlayColors
import kotlin.math.roundToInt

/** Temporary input only. No screenshot is held by the selection window. */
internal class ComicRegionSelector(
    context: Context,
    private val windows: WindowManager,
    private val finish: (ComicBox?) -> Unit,
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val rect = RectF()
    private var x0 = 0f
    private var y0 = 0f
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = OverlayColors.MINT
        strokeWidth = 3 * density
    }
    private val expire = Runnable { finish(null) }
    private var attached = false

    init {
        setWillNotDraw(false)
        setBackgroundColor(0x35000000)
        addView(TextView(context).apply {
            text = "말풍선 둘레를 드래그하세요\n한 번 누르면 취소됩니다"
            setBackgroundColor(OverlayColors.MIDNIGHT)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            textSize = 15f
            val gap = (12 * density).roundToInt()
            setPadding(gap, gap, gap, gap)
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        isClickable = true
        contentDescription = "영역 선택 취소"
    }

    fun show() {
        windows.addView(this, WindowManager.LayoutParams(-1, -1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT))
        attached = true
        postDelayed(expire, 20_000L)
    }

    fun close() {
        removeCallbacks(expire)
        if (attached) {
            attached = false
            windows.removeViewImmediate(this)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!rect.isEmpty) canvas.drawRect(rect, border)
    }

    override fun performClick(): Boolean {
        super.performClick()
        finish(null)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!attached) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = event.x
                y0 = event.y
                getChildAt(0).visibility = View.INVISIBLE
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                rect.set(minOf(x0, event.x), minOf(y0, event.y), maxOf(x0, event.x), maxOf(y0, event.y))
                invalidate()
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (minOf(rect.width(), rect.height()) < 16 * density) return performClick()
                    val point = IntArray(2)
                    getLocationOnScreen(point)
                    finish(ComicBox(point[0] + rect.left.toInt(), point[1] + rect.top.toInt(),
                        point[0] + rect.right.roundToInt(), point[1] + rect.bottom.roundToInt()))
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> finish(null)
        }
        return true
    }
}
