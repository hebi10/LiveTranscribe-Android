package com.charles.livecaptionn.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Point
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import com.charles.livecaptionn.settings.BubbleSide
import kotlin.math.abs
import kotlin.math.roundToInt

/** Follow the finger in window coordinates. Only the horizontal release travels automatically. */
internal class BubbleDragListener(
    private val bounds: () -> BubbleBounds,
    private val position: (View) -> Point,
    private val move: (Int, Int) -> Unit,
    private val dock: (BubbleSide, Int) -> Unit,
    private val restore: () -> Unit,
) : View.OnTouchListener {
    var moving = false
        private set
    private var snap: ValueAnimator? = null
    private var pressed: View? = null
    private var dragged = false
    private var slop = 0
    private var downX = 0f
    private var downY = 0f
    private lateinit var origin: Point
    private lateinit var range: BubbleBounds

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            // Stop at the current frame if the user catches a moving bubble.
            stopAnimation()
            pressed = view
            view.isPressed = true
            dragged = false
            slop = ViewConfiguration.get(view.context).scaledTouchSlop
            origin = position(view)
            range = bounds()
            downX = event.rawX
            downY = event.rawY
            return true
        }
        if (pressed !== view) return true
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            cancel()
            return true
        }
        val dx = event.rawX - downX
        val dy = event.rawY - downY
        val x = range.clampX(origin.x + dx.roundToInt())
        val y = range.clampY(origin.y + dy.roundToInt())
        if (!dragged && (abs(dx) > slop || abs(dy) > slop)) {
            dragged = true
            view.isPressed = false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (dragged) {
                moving = true
                move(x, y)
            }
            MotionEvent.ACTION_UP -> {
                view.isPressed = false
                pressed = null
                if (dragged) {
                    moving = true
                    move(x, y)
                    settle(x, y)
                } else {
                    if (moving) finish(range.side(origin.x), origin.y)
                    view.performClick()
                }
            }
        }
        return true
    }

    private fun settle(x: Int, y: Int) {
        val side = range.side(x)
        val target = range.x(side)
        if (x == target || !ValueAnimator.areAnimatorsEnabled()) {
            finish(side, y)
            return
        }
        snap = ValueAnimator.ofInt(x, target).apply {
            duration = 180L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { move(it.animatedValue as Int, y) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (snap === animation) finish(side, y)
                }
            })
        }
        snap?.start()
    }

    private fun finish(side: BubbleSide, y: Int) {
        snap = null
        moving = false
        dock(side, y)
    }

    private fun stopAnimation() {
        val old = snap
        snap = null
        old?.cancel()
    }

    fun cancel() {
        pressed?.isPressed = false
        pressed = null
        stopAnimation()
        if (moving) {
            moving = false
            restore()
        }
    }
}
