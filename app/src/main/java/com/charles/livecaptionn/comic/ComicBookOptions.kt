package com.charles.livecaptionn.comic

/** Current work only. Terms are applied on the device after translation and never enter a request. */
internal data class ComicBookOptions(val rightToLeft: Boolean = false, val terms: String = "") {
    private val lines = terms.lines().filter { it.isNotBlank() }
    private val labels = lines.associate {
        it.substringBefore('=').trim() to it.substringAfter('=', "").trim()
    }
    val valid = labels.size == lines.size && labels.size <= 20 && labels.all { (key, value) ->
        key.length in 1..32 && value.length in 1..32 && '=' !in value
    }
    private val pattern = if (!valid || labels.isEmpty()) null else
        Regex(labels.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) })

    fun letter(translated: List<ComicBlock>): List<ComicBlock> {
        val names = pattern ?: return translated
        return translated.map { block ->
            block.copy(text = names.replace(block.text) { match -> labels.getValue(match.value) })
        }
    }
}
