package com.charles.livecaptionn.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import kotlin.math.roundToInt

/** One accessible target for a label and optional icon, even on the minimized strip. */
internal class PopupActionButton(
    context: Context,
    label: String,
    description: String,
    private val primary: Boolean = false,
    private val destructive: Boolean = false,
    private val compact: Boolean = false,
    weight: Float = 1f,
    onClick: () -> Unit
) {
    // A queued accessibility click can arrive after Stop disabled the whole strip.
    class ActionView(context: Context) : AppCompatButton(
        ContextThemeWrapper(context, androidx.appcompat.R.style.Theme_AppCompat), null, 0
    ) {
        override fun performClick(): Boolean = isEnabled && super.performClick()
    }

    val view = ActionView(context)
    private var iconId = 0

    init {
        view.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(OverlayChromeMetrics.TOUCH_DP), weight)
            gravity = Gravity.CENTER
            isAllCaps = false
            maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(when {
                primary -> OverlayColors.ON_MINT
                destructive -> OverlayColors.ERROR
                else -> Color.WHITE
            })
            setOnClickListener { onClick() }
            addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left != oldRight - oldLeft) fitIcon()
            }
        }
        setAction(label, description)
        refreshDimensions()
    }

    fun setAction(label: String, description: String, icon: Int = 0) {
        if (view.contentDescription != description) view.contentDescription = description
        if (view.text == label && iconId == icon) return
        view.text = label
        iconId = icon
        fitIcon()
    }

    fun refreshDimensions() = with(view) {
        layoutParams.height = dp(OverlayChromeMetrics.TOUCH_DP)
        minimumHeight = layoutParams.height
        minimumWidth = dp(OverlayChromeMetrics.TOUCH_DP)
        val shape = GradientDrawable().apply {
            cornerRadius = dp(if (compact) 12 else 14).toFloat()
            setColor(when {
                primary -> OverlayColors.MINT
                destructive -> 0x24FF938C
                else -> 0x20FFFFFF
            })
        }
        // Shrink only the visible chrome. Keep the entire 48dp row tappable.
        val vertical = dp(if (compact) 7 else 4)
        val inset = InsetDrawable(shape, dp(3), vertical, dp(3), vertical)
        background = RippleDrawable(ColorStateList.valueOf(0x48FFFFFF), inset, null)
        compoundDrawablePadding = dp(5)
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
            this, dp(11), maxTextPx, 1, TypedValue.COMPLEX_UNIT_PX
        )
        fitIcon()
    }

    /** Keep the label legible first. Center the icon with the text only if both fit. */
    private fun fitIcon() = with(view) {
        val labelWidth = Paint(paint).apply { textSize = maxTextPx.toFloat() }.measureText(text.toString())
        val space = width - labelWidth.roundToInt() - dp(18) - compoundDrawablePadding
        val showIcon = iconId != 0 && space >= dp(18)
        val icon = if (!showIcon) null else ContextCompat.getDrawable(context, iconId)?.mutate()?.apply {
            setTint(currentTextColor)
            setBounds(0, 0, dp(18), dp(18))
        }
        val padding = if (showIcon) space / 2 - dp(1) else dp(7)
        setPaddingRelative(padding, 0, padding, 0)
        setCompoundDrawablesRelative(icon, null, null, null)
    }

    private fun dp(value: Int) = (value * view.resources.displayMetrics.density).roundToInt()
    private val maxTextPx: Int get() = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, 14f, view.resources.displayMetrics
    ).roundToInt().coerceAtLeast(dp(12))
}
