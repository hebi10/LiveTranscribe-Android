package com.charles.livecaptionn.ui

/** Short status in narrow or short split windows; controls retain 48dp touch targets. */
internal fun isSplitCaptionCompact(widthDp: Float, heightDp: Float): Boolean =
    widthDp < 320f || heightDp < 300f

/** The app picker stays in More when its icon, label and help action no longer fit. */
internal fun showSplitPickerBar(widthDp: Float, heightDp: Float, fontScale: Float): Boolean =
    !isSplitCaptionCompact(widthDp, heightDp) && widthDp >= 152f + 128f * fontScale
