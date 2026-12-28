package com.charles.livecaptionn.overlay

import kotlin.math.roundToInt

data class OverlayGeometry(val x: Int, val y: Int, val width: Int, val height: Int)
data class OverlayBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

internal data class OverlayMenuLayout(val window: OverlayGeometry, val height: Int, val below: Boolean)

/** Keep the bottom of the compact caption area, including its menu button, at the same screen Y. */
internal fun placeOverlayMenu(
    compact: OverlayGeometry, bounds: OverlayBounds, desiredHeight: Int, minCaptionHeight: Int,
): OverlayMenuLayout {
    val spaceBelow = (bounds.bottom - compact.y - compact.height).coerceAtLeast(0)
    val spaceAbove = (compact.y - bounds.top).coerceAtLeast(0)
    val roomAbove = spaceAbove + (compact.height - minCaptionHeight).coerceAtLeast(0)
    val below = spaceBelow >= minOf(desiredHeight, roomAbove)
    val height = minOf(desiredHeight, if (below) spaceBelow else roomAbove)
    val growth = if (below) height else minOf(height, spaceAbove)
    return OverlayMenuLayout(
        compact.copy(y = if (below) compact.y else compact.y - growth, height = compact.height + growth),
        height,
        below,
    )
}

/** Positions use screen pixels; the normal window size is retained in the settings' dp units. */
data class OverlayGeometryPreference(val x: Int, val y: Int, val widthDp: Int, val heightDp: Int) {
    fun atDensity(density: Float) = OverlayGeometry(
        x, y, (widthDp * density).roundToInt(), (heightDp * density).roundToInt())
}

/** User preference is distinct from the geometry fitted to the current display and mode. */
class OverlayGeometryState(initialPreference: OverlayGeometryPreference, private var density: Float) {
    constructor(preferred: OverlayGeometry) : this(
        OverlayGeometryPreference(preferred.x, preferred.y, preferred.width, preferred.height), 1f)

    var preference = initialPreference
        private set
    val preferred get() = preference.atDensity(density)

    fun updatePreference(value: OverlayGeometryPreference) {
        preference = value
    }

    fun updateDensity(value: Float) {
        density = value
    }

    fun display(
        bounds: OverlayBounds, minWidth: Int, minHeight: Int,
        minimizedHeight: Int? = null, expandedMinHeight: Int? = null, minimizedWidth: Int? = null
    ): OverlayGeometry {
        val height = minimizedHeight ?: maxOf(preferred.height, expandedMinHeight ?: preferred.height)
        val width = minimizedWidth?.coerceAtMost(preferred.width) ?: preferred.width
        return clampOverlayGeometry(preferred.copy(width = width, height = height), bounds, minWidth,
            minimizedHeight ?: minHeight)
    }

    fun moveTo(
        x: Int, y: Int, bounds: OverlayBounds, minWidth: Int, minHeight: Int,
        minimizedHeight: Int? = null, expandedMinHeight: Int? = null, minimizedWidth: Int? = null
    ) {
        val displayed = display(bounds, minWidth, minHeight, minimizedHeight, expandedMinHeight, minimizedWidth)
        val moved = clampOverlayGeometry(displayed.copy(x = x, y = y), bounds, minWidth,
            minimizedHeight ?: minHeight)
        preference = preference.copy(x = moved.x, y = moved.y)
    }

    fun moveBy(
        dx: Int, dy: Int, bounds: OverlayBounds, minWidth: Int, minHeight: Int,
        minimizedHeight: Int? = null, expandedMinHeight: Int? = null, minimizedWidth: Int? = null
    ) {
        val displayed = display(bounds, minWidth, minHeight, minimizedHeight, expandedMinHeight, minimizedWidth)
        moveTo(displayed.x + dx, displayed.y + dy, bounds, minWidth, minHeight,
            minimizedHeight, expandedMinHeight, minimizedWidth)
    }

    fun resizeTo(width: Int, height: Int, bounds: OverlayBounds, minWidth: Int, minHeight: Int) {
        val normal = display(bounds, minWidth, minHeight)
        val resized = clampOverlayGeometry(normal.copy(width = width, height = height), bounds, minWidth, minHeight)
        preference = OverlayGeometryPreference(resized.x, resized.y,
            (resized.width / density).roundToInt(), (resized.height / density).roundToInt())
    }
}

/** Clamp every edge, allowing minimum dimensions to shrink on very small displays. */
fun clampOverlayGeometry(
    geometry: OverlayGeometry,
    bounds: OverlayBounds,
    minWidth: Int,
    minHeight: Int
): OverlayGeometry {
    val availableWidth = (bounds.right - bounds.left).coerceAtLeast(1)
    val availableHeight = (bounds.bottom - bounds.top).coerceAtLeast(1)
    val width = geometry.width.coerceIn(minWidth.coerceIn(1, availableWidth), availableWidth)
    val height = geometry.height.coerceIn(minHeight.coerceIn(1, availableHeight), availableHeight)
    return OverlayGeometry(
        geometry.x.coerceIn(bounds.left, bounds.left + availableWidth - width),
        geometry.y.coerceIn(bounds.top, bounds.top + availableHeight - height), width, height
    )
}
