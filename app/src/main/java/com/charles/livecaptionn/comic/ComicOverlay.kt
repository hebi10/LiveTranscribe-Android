package com.charles.livecaptionn.comic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import kotlin.math.roundToInt

/** One drawing surface per projection session. The reader underneath owns every gesture. */
internal class ComicOverlay(context: Context) {
    private val display = checkNotNull(context.getSystemService(DisplayManager::class.java)
        ?.getDisplay(Display.DEFAULT_DISPLAY))
    private val windowContext = if (Build.VERSION.SDK_INT >= 30) {
        context.createDisplayContext(display).createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    } else context
    private val windows = checkNotNull(windowContext.getSystemService(WindowManager::class.java))
    private val layer = LetteringView(windowContext)
    private val screen = Point().apply {
        if (Build.VERSION.SDK_INT >= 30) {
            val bounds = windows.maximumWindowMetrics.bounds
            set(bounds.width(), bounds.height())
        } else {
            @Suppress("DEPRECATION")
            display.getRealSize(this)
        }
    }
    private var attached = false
    private var closed = false
    private var mask = emptyList<Rect>()

    /** Includes padding and any displacement, in the capture's coordinate space. */
    val covered: List<Rect> get() = mask

    fun showHint(message: String, width: Int, height: Int) {
        val inset = width / 8
        val top = height / 8
        val notice = ComicBlock(message, inset, top, width - inset, top + minOf(width, height) / 16, dark = true)
        show(listOf(notice), width, height)
    }

    fun show(blocks: List<ComicBlock>, frameWidth: Int, frameHeight: Int) {
        if (closed) return
        val padding = (4 * layer.resources.displayMetrics.density).roundToInt()
            .coerceAtMost((minOf(screen.x, screen.y) - 1) / 2)
        val occupied = mutableListOf<ComicBox>()
        val appearing = layer.letters.isEmpty()
        val letters = blocks.mapNotNull { block ->
            if (block.text.isBlank()) return@mapNotNull null
            val source = ComicBox(block.left, block.top, block.right, block.bottom)
                .project(frameWidth, frameHeight, screen.x, screen.y) ?: return@mapNotNull null
            val width = source.textWidth(block.text.length, sp(15), screen.x - 2 * padding)
            val layout = typeset(block, width, source.height, screen.y - 2 * padding)
            val box = source.place(width + 2 * padding, maxOf(layout.height, source.height) + 2 * padding,
                screen.x, screen.y, occupied)
            occupied += box
            Lettering(box, layout, block.dark, source)
        }
        if (letters.isEmpty()) return hide()

        if (!attached) {
            windows.addView(layer, parameters())
            attached = true
        }
        mask = occupied.mapNotNull { box ->
            box.project(screen.x, screen.y, frameWidth, frameHeight)?.let {
                Rect(it.left, it.top, it.right, it.bottom)
            }
        }
        layer.letters = letters
        layer.visibility = View.VISIBLE
        layer.invalidate()
        if (appearing) {
            layer.animate().cancel()
            layer.alpha = 0f
            layer.animate().alpha(1f).setDuration(120L).start()
        }
    }

    fun hide() {
        mask = emptyList()
        layer.letters = emptyList()
        layer.animate().cancel()
        layer.visibility = View.INVISIBLE
    }

    fun close() {
        if (closed) return
        closed = true
        hide()
        if (attached) {
            try {
                windows.removeViewImmediate(layer)
            } catch (_: IllegalArgumentException) {
                // The system may have removed the window when overlay access was revoked.
            }
            attached = false
        }
    }

    private fun parameters() = LayoutParams(
        LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, LayoutParams.TYPE_APPLICATION_OVERLAY,
        LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_NOT_FOCUSABLE or
            LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 30) {
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else {
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= 31) {
            // Input dispatch checks the opacity of the window, including its transparent pixels.
            val input = checkNotNull(windowContext.getSystemService(InputManager::class.java))
            alpha = input.maximumObscuringOpacityForTouch * 0.98f
        }
    }

    private fun sp(size: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, size.toFloat(), layer.resources.displayMetrics)

    private fun typeset(block: ComicBlock, width: Int, height: Int, available: Int): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (block.dark) Color.rgb(242, 242, 242) else Color.BLACK
            typeface = Typeface.DEFAULT_BOLD
        }
        fun measure(lines: Int = Int.MAX_VALUE, text: String = block.text) =
            StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setBreakStrategy(LineBreaker.BREAK_STRATEGY_BALANCED)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.15f)
                .setIncludePad(false)
                .setUseLineSpacingFromFallbacks(true)
                .setMaxLines(lines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()

        val target = maxOf(height, (sp(15) * 1.4f).roundToInt()).coerceAtMost(available)
        for (size in 15 downTo 12) {
            paint.textSize = sp(size)
            if (height > width && ' ' in block.text) {
                val wrapped = comicWrap(block.text) { paint.measureText(it) <= width }
                if (wrapped != block.text) {
                    val wholeWords = measure(text = wrapped)
                    if (wholeWords.height <= target) return wholeWords
                }
            }
            val layout = measure()
            if (layout.height <= target) return layout
        }
        paint.textSize = sp(11)
        val layout = measure()
        if (layout.height <= available) return layout
        return measure(layout.getLineForVertical(available).coerceAtLeast(1))
    }
}

private data class Lettering(
    val box: ComicBox, val layout: StaticLayout, val dark: Boolean, val source: ComicBox,
)

private class LetteringView(context: Context) : View(context) {
    var letters = emptyList<Lettering>()
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val radius = 8 * resources.displayMetrics.density
    private val offset = IntArray(2)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Older systems can inset the window even when the capture includes both system bars.
        getLocationOnScreen(offset)
        val screen = canvas.save()
        canvas.translate(-offset[0].toFloat(), -offset[1].toFloat())
        for ((box, layout, dark, source) in letters) {
            val saved = canvas.save()
            canvas.clipRect(box.left, box.top, box.right, box.bottom)
            backgroundPaint.color = if (dark) Color.rgb(22, 22, 24) else Color.WHITE
            // Tall columns often sit inside an oval. Keep the wider horizontal backing
            // at the translated lines, away from the curved inked edges of the balloon.
            if (source.height > source.width * 1.5f) {
                val pad = radius / 2
                canvas.drawRoundRect(source.left - pad, source.top - pad, source.right + pad,
                    source.bottom + pad, radius, radius, backgroundPaint)
                val center = (box.top + box.bottom) / 2f
                val halfHeight = layout.height / 2f + pad
                val halfWidth = (0 until layout.lineCount).maxOf { layout.getLineWidth(it) } / 2f + pad
                val x = (box.left + box.right) / 2f
                canvas.drawRoundRect(x - halfWidth, center - halfHeight, x + halfWidth, center + halfHeight,
                    radius, radius, backgroundPaint)
            } else {
                canvas.drawRoundRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(),
                    box.bottom.toFloat(), radius, radius, backgroundPaint)
            }
            canvas.translate(box.left + (box.width - layout.width) / 2f,
                box.top + (box.height - layout.height) / 2f)
            layout.draw(canvas)
            canvas.restoreToCount(saved)
        }
        canvas.restoreToCount(screen)
    }
}
