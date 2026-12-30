package com.charles.livecaptionn.overlay

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.widget.ImageButton
import android.widget.ImageView
import kotlin.math.roundToInt

/** Match the comic and caption handles, including the touch target and status dot. */
internal fun ImageButton.styleBubble(indicator: GradientDrawable) {
    fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    minimumHeight = dp(OverlayChromeMetrics.TOUCH_DP)
    minimumWidth = minimumHeight
    setPadding(dp(10), dp(10), dp(10), dp(10))
    scaleType = ImageView.ScaleType.CENTER_INSIDE
    imageTintList = ColorStateList.valueOf(Color.WHITE)
    val circle = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(OverlayColors.CARD)
        setStroke(dp(1), OverlayColors.BORDER)
    }
    background = RippleDrawable(ColorStateList.valueOf(0x38FFFFFF), circle, null)
    indicator.shape = GradientDrawable.OVAL
    indicator.setStroke(dp(2), OverlayColors.CARD)
    foreground = LayerDrawable(arrayOf(indicator)).apply {
        setLayerSize(0, dp(14), dp(14))
        setLayerGravity(0, Gravity.BOTTOM or Gravity.END)
    }
}
