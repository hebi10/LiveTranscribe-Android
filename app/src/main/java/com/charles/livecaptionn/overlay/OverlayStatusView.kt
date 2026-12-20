package com.charles.livecaptionn.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.charles.livecaptionn.R
import com.charles.livecaptionn.service.CaptionPhase
import kotlin.math.roundToInt

/** One accessible announcement, including while an indeterminate reconnection is in progress. */
internal class OverlayStatusView(context: Context) : LinearLayout(context) {
    private val dot = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val indicator = ImageView(context)
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
        indeterminateTintList = ColorStateList.valueOf(OverlayColors.MINT)
        visibility = GONE
    }
    private val label = TextView(context)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        for (child in listOf(indicator, progress, label)) {
            child.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(child, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        refreshDimensions()
    }

    fun refreshDimensions() {
        fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
        indicator.layoutParams = LayoutParams(dp(16), dp(16))
        progress.layoutParams = LayoutParams(dp(16), dp(16))
        label.textSize = 14f
        label.setPaddingRelative(dp(5), 0, 0, 0)
        dot.setSize(dp(8), dp(8))
        indicator.scaleType = ImageView.ScaleType.CENTER_INSIDE
    }

    fun show(ui: OverlayUiState, text: String = overlayStatusLabel(ui)) {
        if (label.text == text) return
        val recovering = text == RECOVERING_STATUS
        val paused = ui.isPaused && !ui.stopping
        val color = when {
            ui.phase == CaptionPhase.ERROR -> OverlayColors.ERROR
            paused || ui.stopping || text == NO_SPEECH_STATUS -> OverlayColors.SUBTLE
            else -> OverlayColors.MINT
        }
        progress.visibility = if (recovering) VISIBLE else GONE
        indicator.visibility = if (recovering) GONE else VISIBLE
        if (paused) indicator.setImageResource(R.drawable.ic_overlay_pause)
        else {
            dot.setColor(color)
            indicator.setImageDrawable(dot)
        }
        indicator.imageTintList = ColorStateList.valueOf(color)
        label.setTextColor(if (recovering) OverlayColors.SUBTLE else color)
        label.text = text
        contentDescription = text
    }
}
