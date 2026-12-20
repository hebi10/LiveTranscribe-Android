package com.charles.livecaptionn.comic

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay

internal class ComicRateLimited(val retryAllowed: Boolean = true) : java.io.IOException()

internal class ComicTranslation(
    private val online: Boolean,
    private val translate: suspend (List<String>) -> List<String>,
) {
    private val memory = ComicMemory()

    suspend fun run(blocks: List<ComicBlock>, display: (List<ComicBlock>) -> Unit) {
        fun publish() {
            val visible = blocks.mapNotNull { block ->
                memory[block.text]?.let { block.copy(text = it) }
            }
            if (visible.isNotEmpty()) display(visible)
        }
        currentCoroutineContext().ensureActive()
        val missing = blocks.map { it.text }.distinct().filter { memory[it] == null }
        publish()
        // Batch online. The offline native engine translates one utterance at a time.
        for (chunk in missing.chunked(if (online) 12 else 1)) {
            val results = try {
                translate(chunk)
            } catch (busy: ComicRateLimited) {
                // A cancelled HTTP call can still occupy the relay's single slot for this installation.
                // Retry only the current page once, with a fresh proof and nonce.
                if (!online || !busy.retryAllowed) throw busy
                delay(1_250L)
                translate(chunk)
            }
            currentCoroutineContext().ensureActive()
            check(results.size == chunk.size && results.all { it.isNotBlank() })
            chunk.forEachIndexed { i, text -> memory.put(text, results[i]) }
            publish()
        }
    }

    fun clear() = memory.clear()
}
