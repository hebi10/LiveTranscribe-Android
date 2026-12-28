package com.charles.livecaptionn.comic

import android.content.Context
import android.graphics.Bitmap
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
import kotlin.math.ceil
import kotlin.math.roundToInt

/** One drawing surface per projection session. The reader underneath owns every gesture. */
internal class ComicOverlay(context: Context) {
    private val display = checkNotNull(context.getSystemService(DisplayManager::class.java)
        ?.getDisplay(Display.DEFAULT_DISPLAY))
    private val windowContext = if (Build.VERSION.SDK_INT >= 30) {
        context.createDisplayContext(display).createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    } else context
    private val windows = checkNotNull(windowContext.getSystemService(WindowManager::class.java))
    private val screen = Point().apply {
        if (Build.VERSION.SDK_INT >= 30) {
            val bounds = windows.maximumWindowMetrics.bounds
            set(bounds.width(), bounds.height())
        } else {
            @Suppress("DEPRECATION")
            display.getRealSize(this)
        }
    }
    private val renderer = ComicRenderer(screen, windowContext.resources.displayMetrics.density) { size ->
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size.toFloat(), windowContext.resources.displayMetrics)
    }
    private val layer = LetteringView(windowContext, renderer)
    private var attached = false
    private var closed = false
    private var mask = emptyList<Rect>()

    /** Includes padding and any displacement, in the capture's coordinate space. */
    val covered: List<Rect> get() = mask

    /** Attach below the toolbar so lettering can never cover the controls. */
    fun prepare() {
        if (attached || closed) return
        layer.visibility = View.INVISIBLE
        windows.addView(layer, parameters())
        attached = true
    }

    fun showHint(message: String, width: Int, height: Int) {
        val inset = width / 8
        val top = height / 8
        val notice = ComicBlock(message, inset, top, width - inset, top + minOf(width, height) / 16, dark = true)
        show(listOf(notice), width, height)
    }

    fun show(blocks: List<ComicBlock>, frameWidth: Int, frameHeight: Int) {
        if (closed) return
        val appearing = layer.letters.isEmpty()
        val letters = renderer.arrange(blocks, frameWidth, frameHeight)
        if (letters.isEmpty()) return hide()

        prepare()
        mask = letters.flatMap { it.backdrop.captureMasks(it.box) }.mapNotNull { box ->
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
}

/** Scale exported lettering to a 400 dp page, independent of the exporting phone's display settings. */
internal fun drawComicImage(bitmap: Bitmap, translated: List<ComicBlock>) {
    require(!bitmap.isRecycled && bitmap.isMutable)
    val bounds = Point(bitmap.width, bitmap.height)
    val density = (minOf(bounds.x, bounds.y) / 400f).coerceAtLeast(0.5f)
    val renderer = ComicRenderer(bounds, density) { size -> size * density }
    val letters = renderer.arrange(translated, bounds.x, bounds.y)
    require(letters.isNotEmpty())
    renderer.draw(Canvas(bitmap), letters)
}

private class ComicRenderer(
    private val screen: Point,
    private val density: Float,
    private val sp: (Int) -> Float,
) {
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val radius = 8 * density

    fun arrange(blocks: List<ComicBlock>, frameWidth: Int, frameHeight: Int): List<Lettering> {
        val padding = (4 * density).roundToInt()
            .coerceAtMost((minOf(screen.x, screen.y) - 1) / 2)
        val dialogue = blocks.mapNotNull { block ->
            if (block.text.isBlank()) return@mapNotNull null
            val source = ComicBox(block.left, block.top, block.right, block.bottom)
                .project(frameWidth, frameHeight, screen.x, screen.y) ?: return@mapNotNull null
            block to source
        }

        val occupied = mutableListOf<ComicBox>()
        return dialogue.map { (block, source) ->
            val width = source.textWidth(block.text.length, sp(15), screen.x - 2 * padding)
            val layout = typeset(block, width, source.height, screen.y - 2 * padding)
            val box = source.place(layout.inkWidth() + 2 * padding, layout.height + 2 * padding,
                screen.x, screen.y, occupied) ?: return reflow(dialogue, padding)
            occupied += box
            Lettering(box, layout, block.dark, source.padded(padding, screen.x, screen.y))
        }
    }

    // On dense pages, give each translation a separate area and measure its lines again.
    private fun reflow(dialogue: List<Pair<ComicBlock, ComicBox>>, padding: Int): List<Lettering> {
        val minRow = (sp(15) * 1.5f).roundToInt() + 2 * padding
        val slots = comicReadingSlots(dialogue.size, screen.x, screen.y, minRow)
        return dialogue.mapIndexed { i, (block, source) ->
            val slot = slots[i]
            val inset = minOf(padding, (minOf(slot.width, slot.height) - 1) / 2)
            val height = slot.height - 2 * inset
            val layout = typeset(block, slot.width - 2 * inset, height, height)
            val box = source.centered(layout.inkWidth() + 2 * inset, layout.height + 2 * inset, slot)
            Lettering(box, layout, block.dark, source.padded(padding, screen.x, screen.y))
        }
    }

    // StaticLayout.width is the wrapping limit, often much wider than the centered lines.
    private fun StaticLayout.inkWidth() = ceil((0 until lineCount).maxOf { getLineWidth(it) }).toInt()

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

    fun draw(canvas: Canvas, letters: List<Lettering>) {
        // Every original must be covered before drawing any Korean text. A later source
        // can extend underneath an earlier translation, even when the labels are disjoint.
        for (letter in letters) drawBackground(canvas, letter.backdrop, letter.dark)
        for ((box, layout, dark) in letters) {
            val saved = canvas.save()
            canvas.clipRect(box.left, box.top, box.right, box.bottom)
            drawBackground(canvas, box, dark)
            canvas.translate(box.left + (box.width - layout.width) / 2f,
                box.top + (box.height - layout.height) / 2f)
            layout.draw(canvas)
            canvas.restoreToCount(saved)
        }
    }

    private fun drawBackground(canvas: Canvas, box: ComicBox, dark: Boolean) {
        backgroundPaint.color = if (dark) Color.rgb(22, 22, 24) else Color.WHITE
        canvas.drawRoundRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(),
            box.bottom.toFloat(), radius, radius, backgroundPaint)
    }
}

private data class Lettering(
    val box: ComicBox, val layout: StaticLayout, val dark: Boolean, val backdrop: ComicBox,
)

private class LetteringView(context: Context, private val renderer: ComicRenderer) : View(context) {
    var letters = emptyList<Lettering>()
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
        renderer.draw(canvas, letters)
        canvas.restoreToCount(screen)
    }
}
