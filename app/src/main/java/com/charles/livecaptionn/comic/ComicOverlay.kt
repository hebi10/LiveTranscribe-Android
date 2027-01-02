package com.charles.livecaptionn.comic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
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

/** Page counts only. No source text, translated text or coordinates are retained here. */
internal data class ComicLayoutCounts(val requested: Int = 0, val placed: Int = 0, val truncated: Int = 0)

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
    private val windowAlpha = if (Build.VERSION.SDK_INT >= 31) {
        // Input dispatch considers the entire window, including its transparent pixels.
        checkNotNull(windowContext.getSystemService(InputManager::class.java)).maximumObscuringOpacityForTouch * .98f
    } else 1f

    private val renderer = ComicRenderer(screen, windowContext.resources.displayMetrics.density,
        translucentWindow = Build.VERSION.SDK_INT >= 31) { size ->
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size.toFloat(), windowContext.resources.displayMetrics)
    }
    private val layer = LetteringView(windowContext, renderer)
    private var attached = false
    private var closed = false
    private var mask = emptyList<Rect>()
    var lastLayout = ComicLayoutCounts()
        private set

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
        lastLayout = ComicLayoutCounts()
    }

    fun paper(bitmap: Bitmap, blocks: List<ComicBlock>) =
        bitmap.comicPaper(blocks, screen, windowAlpha, renderer.padding)

    fun show(
        blocks: List<ComicBlock>, frameWidth: Int, frameHeight: Int,
        paper: Map<ComicBox, ComicPaper> = emptyMap(),
    ) {
        if (closed) return
        val appearing = layer.letters.isEmpty()
        val letters = renderer.arrange(blocks, frameWidth, frameHeight, paper).map { letter ->
            val patch = paper[letter.source.bounds] ?: return@map letter
            letter.copy(paper = patch, backdrop = patch.balloon ?: letter.backdrop)
        }
        if (letters.isEmpty()) {
            hide()
            lastLayout = ComicLayoutCounts(requested = blocks.size)
            return
        }

        prepare()
        mask = letters.flatMap { it.backdrop.captureMasks(it.box) }.mapNotNull { box ->
            box.project(screen.x, screen.y, frameWidth, frameHeight)?.let {
                Rect(it.left, it.top, it.right, it.bottom)
            }
        }
        layer.letters = letters
        layer.visibility = View.VISIBLE
        layer.invalidate()
        lastLayout = ComicLayoutCounts(blocks.size, letters.size, letters.count { it.truncated })
        if (appearing) {
            layer.animate().cancel()
            layer.alpha = 0f
            layer.animate().alpha(1f).setDuration(120L).start()
        }
    }

    fun hide() {
        mask = emptyList()
        lastLayout = ComicLayoutCounts()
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
        alpha = windowAlpha
    }
}

/** Scale exported lettering to a 400 dp page, independent of the exporting phone's display settings. */
internal fun drawComicImage(bitmap: Bitmap, translated: List<ComicBlock>) {
    require(!bitmap.isRecycled && bitmap.isMutable)
    ComicImageLayout(bitmap.width, bitmap.height, translated).draw(bitmap, 0)
}

/** Use the paper tone only when the patch is fairly uniform and preserves strong contrast. */
internal fun Bitmap.withComicBackgrounds(blocks: List<ComicBlock>) = blocks.map { block ->
    val samples = mutableListOf<Int>()
    for (i in 1..7) for (j in 1..5) {
        val x = (block.left + (block.right - block.left) * i / 8).coerceIn(0, width - 1)
        val y = (block.top + (block.bottom - block.top) * j / 6).coerceIn(0, height - 1)
        val color = getPixel(x, y)
        val low = minOf(Color.red(color), Color.green(color), Color.blue(color))
        val high = maxOf(Color.red(color), Color.green(color), Color.blue(color))
        if (Color.alpha(color) == 255 && high - low <= 65 &&
            (if (block.dark) high <= 90 else low >= 180)) samples += color
    }
    if (samples.size < 14) block else block.copy(background = samples.sorted()[samples.size / 2])
}

/** Layout in the complete image's coordinate system so a seam never splits a label. */
internal class ComicImageLayout(val width: Int, val height: Int, translated: List<ComicBlock>) {
    // Gallery readers fit the page to its width. A short panel must not shrink
    // the type a second time just because its height is less than its width.
    private val density = (width / 400f).coerceIn(0.5f, 4.8f)
    private val renderer = ComicRenderer(Point(width, height), density) { size -> size * density }
    private val arranged = renderer.arrange(translated, width, height).also { require(it.isNotEmpty()) }
    private val margin = minOf((8 * density).roundToInt(), (width - 1) / 2)
    private val overflow = arranged.filter { it.truncated }
    private val letters = if (overflow.isEmpty()) arranged else {
        val references = overflow.withIndex().associate { (index, letter) -> letter to index + 1 }
        arranged.map { letter ->
            val number = references[letter]
            if (number == null) letter else renderer.numbered(letter, number)
        }
    }
    private val appendix = if (overflow.isEmpty()) null else {
        val full = overflow.mapIndexed { i, letter -> "${i + 1}. ${letter.source.text}" }.joinToString("\n\n")
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 15f * density }
        StaticLayout.Builder.obtain(full, 0, full.length, paint, width - 2 * margin).build()
    }
    val outputHeight = height + (appendix?.let { it.height + 2 * margin } ?: 0)

    fun draw(bitmap: Bitmap, top: Int) {
        val canvas = Canvas(bitmap)
        canvas.translate(0f, -top.toFloat())
        if (top < height) renderer.draw(canvas, letters)
        if (top >= height && appendix != null) {
            canvas.drawColor(Color.WHITE)
            canvas.translate(margin.toFloat(), (height + margin).toFloat())
            appendix.draw(canvas)
        }
    }
}

private class ComicRenderer(
    private val screen: Point,
    private val density: Float,
    private val translucentWindow: Boolean = false,
    private val sp: (Int) -> Float,
) {
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val inkPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
    }
    private val radius = 8 * density
    val padding = (4 * density).roundToInt().coerceAtMost((minOf(screen.x, screen.y) - 1) / 2)

    fun arrange(
        blocks: List<ComicBlock>, frameWidth: Int, frameHeight: Int,
        paper: Map<ComicBox, ComicPaper> = emptyMap(),
    ): List<Lettering> {
        val dialogue = blocks.mapNotNull { block ->
            if (block.text.isBlank()) return@mapNotNull null
            val source = ComicBox(block.left, block.top, block.right, block.bottom)
                .project(frameWidth, frameHeight, screen.x, screen.y) ?: return@mapNotNull null
            block to source
        }

        val occupied = mutableListOf<ComicBox>()
        return dialogue.map { (block, source) ->
            val balloon = paper[block.bounds]?.balloon
            val available = if (balloon == null) screen.x - 2 * padding
                else (2 * minOf((source.left + source.right) / 2 - balloon.left,
                    balloon.right - (source.left + source.right) / 2) - 2 * padding).coerceAtLeast(source.width)
            val width = source.textWidth(block.text.length, sp(15), available)
            val (layout, clipped) = typeset(block, width, source.height, screen.y - 2 * padding)
            val box = source.place(layout.inkWidth() + 2 * padding, layout.height + 2 * padding,
                screen.x, screen.y, occupied) ?: return reflow(dialogue, padding)
            occupied += box
            Lettering(box, layout, block, source.padded(padding, screen.x, screen.y), clipped)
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
            val (layout, clipped) = typeset(block, slot.width - 2 * inset, height, height)
            val box = source.centered(layout.inkWidth() + 2 * inset, layout.height + 2 * inset, slot)
            Lettering(box, layout, block, source.padded(padding, screen.x, screen.y), clipped)
        }
    }

    // StaticLayout.width is the wrapping limit, often much wider than the centered lines.
    private fun StaticLayout.inkWidth() = ceil((0 until lineCount).maxOf { getLineWidth(it) }).toInt()

    private data class Fit(val layout: StaticLayout, val clipped: Boolean = false)

    private fun typeset(block: ComicBlock, width: Int, height: Int, available: Int): Fit {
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
            if ((height > width || block.verticalColumns) && ' ' in block.text) {
                val wrapped = comicWrap(block.text) { paint.measureText(it) <= width }
                if (wrapped != block.text) {
                    val wholeWords = measure(text = wrapped)
                    if (wholeWords.height <= target) return Fit(wholeWords)
                }
            }
            val layout = measure()
            if (layout.height <= target) return Fit(layout)
        }
        // On a short balloon prefer normal word wrapping to losing a sentence.
        if ('\n' in block.text) {
            val compact = block.text.replace('\n', ' ')
            for (size in 15 downTo 12) {
                paint.textSize = sp(size)
                val layout = measure(text = compact)
                if (layout.height <= target) return Fit(layout)
            }
        }
        paint.textSize = sp(11)
        val layout = measure()
        if (layout.height <= available) return Fit(layout)
        // Retain the decision even if the device's StaticLayout reports no ellipsis.
        return Fit(measure(layout.getLineForVertical(available).coerceAtLeast(1)), clipped = true)
    }

    fun numbered(letter: Lettering, number: Int): Lettering {
        val box = letter.box
        val source = letter.source.copy(text = "[$number] " + letter.source.text)
        return letter.copy(layout = typeset(source, box.width, box.height, box.height).layout)
    }

    fun draw(canvas: Canvas, letters: List<Lettering>) {
        // Every original must be covered before drawing any Korean text. A later source
        // can extend underneath an earlier translation, even when the labels are disjoint.
        for (letter in letters) drawBackground(canvas, letter.backdrop, letter)
        for (letter in letters) {
            val (box, layout, source) = letter
            val saved = canvas.save()
            canvas.clipRect(box.left, box.top, box.right, box.bottom)
            // The source correction is already painted. Keep a solid backing on
            // displaced labels without stamping a second grey shape across a column.
            if (letter.paper == null) drawBackground(canvas, box, letter)
            else {
                val clip = canvas.save()
                val area = letter.backdrop
                canvas.clipOutRect(area.left, area.top, area.right, area.bottom)
                drawBackground(canvas, box, letter.copy(paper = null))
                canvas.restoreToCount(clip)
            }
            val dx = box.left + (box.width - layout.width) / 2f
            val dy = box.top + (box.height - layout.height) / 2f
            if (letter.paper == null) {
                canvas.translate(dx, dy)
                drawLettering(canvas, layout, source.dark)
            } else {
                // TextLayout may reset a paint filter between lines. Draw all
                // glyphs as a single alpha mask, then tint in screen coordinates.
                val ink = canvas.saveLayer(box.left.toFloat(), box.top.toFloat(),
                    box.right.toFloat(), box.bottom.toFloat(), null)
                canvas.translate(dx, dy)
                layout.draw(canvas)
                canvas.translate(-dx, -dy)
                inkPaint.shader = letter.paper.shader
                inkPaint.colorFilter = letter.paper.ink
                canvas.drawRect(box.left.toFloat(), box.top.toFloat(),
                    box.right.toFloat(), box.bottom.toFloat(), inkPaint)
                inkPaint.shader = null
                inkPaint.colorFilter = null
                canvas.restoreToCount(ink)
            }
            canvas.restoreToCount(saved)
        }
    }

    private fun drawLettering(canvas: Canvas, layout: StaticLayout, dark: Boolean) {
        if (!translucentWindow) {
            layout.draw(canvas)
            return
        }

        // Window alpha must let gestures through. Keep the paper tone outside the
        // glyphs, but give their edges maximum contrast even on grey or tinted paper.
        val paint = layout.paint
        paint.strokeJoin = Paint.Join.ROUND
        paint.style = Paint.Style.STROKE
        paint.color = if (dark) Color.BLACK else Color.WHITE
        paint.strokeWidth = minOf(4f * density, 0.28f * paint.textSize)
        layout.draw(canvas)

        // A small increase in stroke weight keeps the counters in small Hangul open.
        paint.style = Paint.Style.FILL_AND_STROKE
        paint.color = if (dark) Color.WHITE else Color.BLACK
        paint.strokeWidth = 0.02f * paint.textSize
        layout.draw(canvas)
    }

    private fun drawBackground(canvas: Canvas, box: ComicBox, letter: Lettering) {
        val source = letter.source
        backgroundPaint.color = source.background ?: if (source.dark) Color.rgb(22, 22, 24) else Color.WHITE
        backgroundPaint.shader = letter.paper?.shader
        canvas.drawRoundRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(),
            box.bottom.toFloat(), radius, radius, backgroundPaint)
        backgroundPaint.shader = null
    }
}

private data class Lettering(
    val box: ComicBox, val layout: StaticLayout, val source: ComicBlock, val backdrop: ComicBox,
    val clipped: Boolean,
    val paper: ComicPaper? = null,
) {
    val truncated: Boolean get() = clipped || layout.height > box.height ||
        (0 until layout.lineCount).any { layout.getEllipsisCount(it) > 0 || layout.getLineWidth(it) > box.width }
}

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
