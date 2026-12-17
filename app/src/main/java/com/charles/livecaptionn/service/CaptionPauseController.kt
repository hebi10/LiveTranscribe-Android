package com.charles.livecaptionn.service

import com.charles.livecaptionn.speech.SpeechEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope

/** Main-thread owner of the requested pause state during service preparation. */
internal class CaptionPauseController {
    @Volatile var paused = false
        private set
    @Volatile var generation = 0L
        private set
    var hasStarted = false
        private set
    private var engine: SpeechEngine? = null
    @Volatile private var activeTranslation: Job? = null

    fun accepts(submittedGeneration: Long): Boolean = !paused && generation == submittedGeneration

    /** Only the serial translation worker enters here. Do not cancel its queue or committed history I/O. */
    suspend fun translateIfCurrent(submittedGeneration: Long, translate: suspend () -> String): String? =
        supervisorScope {
            if (!accepts(submittedGeneration)) return@supervisorScope null
            val pending = async(start = CoroutineStart.LAZY) { translate() }
            activeTranslation = pending
            try {
                // A pause between the first check and registration must invalidate this job too.
                if (!accepts(submittedGeneration)) pending.cancel()
                pending.await().takeIf { accepts(submittedGeneration) }
            } catch (cancelled: CancellationException) {
                coroutineContext.ensureActive()
                if (accepts(submittedGeneration)) throw cancelled
                null
            } finally {
                activeTranslation = null
            }
        }

    fun attach(engine: SpeechEngine) {
        this.engine = engine
        if (!paused) startIfReady()
    }

    fun toggle() {
        paused = !paused
        if (paused) {
            generation++
            activeTranslation?.cancel()
            if (hasStarted) engine?.pause()
        } else if (hasStarted) {
            engine?.resume()
        } else {
            startIfReady()
        }
    }

    private fun startIfReady() {
        val readyEngine = engine ?: return
        readyEngine.start()
        hasStarted = true
    }
}
