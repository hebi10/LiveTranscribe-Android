package com.charles.livecaptionn.translation

/** Translation exceeded its processing deadline; caller cancellation remains separate. */
class TranslationTimeoutException(message: String, cause: Throwable? = null) : Exception(message, cause)

interface TranslationRepository {
    /** @throws TranslationTimeoutException if translation exceeds its processing deadline. */
    suspend fun translate(
        text: String,
        sourceCode: String,
        targetCode: String,
        autoDetect: Boolean
    ): String

    /** Confirmed comic text has a per-balloon source, including ambiguous Han-only lines. */
    suspend fun translateComic(text: String, sourceCode: String): String =
        translate(text, sourceCode, "ko", false)

    /**
     * Eagerly download / warm up any offline assets required to translate
     * from [sourceCode] to [targetCode]. Safe to call repeatedly. Default
     * implementation is a no-op for backends that have nothing to prefetch.
     */
    suspend fun prewarm(sourceCode: String, targetCode: String) {}

    /** Optional best-effort second pass; no-op for backends without a correction model. */
    suspend fun refineKoreanSubtitle(translation: String): String = translation

    /**
     * Release any held resources (cached translators, HTTP clients, etc.).
     * Called when the repository is no longer needed.
     */
    fun close() {}
}
