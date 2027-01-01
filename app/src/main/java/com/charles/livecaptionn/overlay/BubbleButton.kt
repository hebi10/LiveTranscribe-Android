package com.charles.livecaptionn.overlay

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageButton
import android.widget.ImageView
import com.charles.livecaptionn.R
import com.charles.livecaptionn.settings.BubbleSide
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

/** Offer the same safe docking as drag without requiring a precise swipe. */
internal fun ImageButton.enableBubbleMoves(
    bounds: () -> BubbleBounds,
    current: () -> Pair<BubbleSide, Int>,
    dock: (BubbleSide, Int) -> Unit,
) {
    val step = (OverlayChromeMetrics.TOUCH_DP * resources.displayMetrics.density).roundToInt()
    fun target(action: Int): Pair<BubbleSide, Int>? {
        val (side, y) = current()
        val area = bounds()
        val next = when (action) {
            R.id.overlay_move_left -> BubbleSide.LEFT to y
            R.id.overlay_move_right -> BubbleSide.RIGHT to y
            R.id.overlay_move_up -> side to area.clampY(y - step)
            R.id.overlay_move_down -> side to area.clampY(y + step)
            else -> return null
        }
        return next.takeUnless { it.first == side && it.second == y }
    }
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            fun offer(id: Int, label: String) {
                if (target(id) != null) info.addAction(AccessibilityNodeInfo.AccessibilityAction(id, label))
            }
            offer(R.id.overlay_move_left, "버블 왼쪽으로 이동")
            offer(R.id.overlay_move_right, "버블 오른쪽으로 이동")
            offer(R.id.overlay_move_up, "버블 위로 이동")
            offer(R.id.overlay_move_down, "버블 아래로 이동")
        }

        override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
            val next = target(action) ?: return super.performAccessibilityAction(host, action, args)
            if (!host.isEnabled || !host.isShown) return false
            dock(next.first, next.second)
            return true
        }
    }
}
