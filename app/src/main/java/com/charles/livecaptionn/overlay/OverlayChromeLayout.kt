package com.charles.livecaptionn.overlay

import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CaptionTask
import kotlin.math.roundToInt

/** Popup controls stay legible above video, independent of the application's appearance setting. */
internal object OverlayChromeMetrics {
    const val TOUCH_DP = 48
    const val VERTICAL_PADDING_DP = 4
    const val MINIMIZED_HEIGHT_DP = 56
    const val LABELED_CONTROL_MIN_WIDTH_DP = 64
}

/** Balance rows (3 + 2 rather than 4 + 1) without shrinking the buttons. */
internal fun overlayActionColumns(availableDp: Int, count: Int, fontScale: Float): Int {
    val labelWidth = (56f * fontScale).roundToInt()
    val cell = maxOf(OverlayChromeMetrics.LABELED_CONTROL_MIN_WIDTH_DP, labelWidth)
    val capacity = (availableDp / cell).coerceAtLeast(1)
    return if (capacity >= count && count < 6) count else minOf(capacity, (count + 1) / 2)
}

internal fun popupOpacity(requested: Float, focusCaption: Boolean): Float =
    requested.coerceIn(if (focusCaption) 0.94f else 0.2f, 1f)

internal fun CaptionSettings.supportsPairedOriginal() =
    task == CaptionTask.TRANSLATE && processingEngine == CaptionProcessingEngine.OFFLINE

internal data class OverlayChromeState(
    val normalHeader: Boolean,
    val minimizedHeader: Boolean,
    val expandedControls: Boolean,
    val captionBody: Boolean,
    val resizeHandle: Boolean,
    val latestAction: Boolean,
    val stopEnabled: Boolean
)

internal fun overlayChromeState(ui: OverlayUiState, followingLatest: Boolean): OverlayChromeState =
    OverlayChromeState(
        normalHeader = !ui.minimized,
        minimizedHeader = ui.minimized,
        expandedControls = ui.controlsExpanded && !ui.minimized,
        captionBody = !ui.minimized,
        resizeHandle = !ui.minimized,
        latestAction = !ui.minimized && !followingLatest,
        stopEnabled = !ui.stopping
    )
