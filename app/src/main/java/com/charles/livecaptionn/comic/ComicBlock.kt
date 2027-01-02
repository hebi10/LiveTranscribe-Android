package com.charles.livecaptionn.comic

/** Coordinates in the original frame, right/bottom exclusive. Never persisted. */
internal data class ComicBlock(
    val text: String,
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val dark: Boolean = false,
    val background: Int? = null,
    val hasFurigana: Boolean = false,
    val verticalColumns: Boolean = false,
)

// Recognizers occasionally read a balloon outline as a parenthesis. Check the full
// dialogue, never an individual OCR line or one chunk of a longer translation.
internal fun String.trimComicParentheses(): String {
    if (length < 2 || (first() !in "(（" && last() !in ")）")) return this
    if (none(Char::isLetter)) return this

    // Stop as soon as the edge has a partner, even if a later aside is incomplete.
    fun unmatched(range: IntProgression, open: String, close: String): Boolean {
        var depth = 0
        for (i in range) {
            when (this[i]) {
                in open -> depth++
                in close -> if (--depth == 0) return false
            }
        }
        return true
    }
    return when {
        first() in "(（" && unmatched(indices, "(（", ")）") -> drop(1).trimStart()
        last() in ")）" && this[lastIndex - 1] !in ":;=-^" &&
            unmatched(indices.reversed(), ")）", "(（") -> dropLast(1).trimEnd()
        else -> this
    }
}
