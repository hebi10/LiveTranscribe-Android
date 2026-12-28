package com.charles.livecaptionn.comic

/** Coordinates in the original frame, right/bottom exclusive. Never persisted. */
internal data class ComicBlock(
    val text: String,
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val dark: Boolean = false,
    val background: Int? = null,
    val hasFurigana: Boolean = false,
)
