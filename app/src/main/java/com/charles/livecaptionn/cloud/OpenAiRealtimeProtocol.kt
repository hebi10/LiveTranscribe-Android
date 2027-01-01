package com.charles.livecaptionn.cloud

import java.util.Base64
import org.json.JSONException
import org.json.JSONObject

internal data class OpenAiProtocolUpdate(
    val outbound: List<String> = emptyList(),
    val events: List<CloudCaptionEvent> = emptyList(),
)

/** One instance per WebSocket. The caller serializes all input and provider messages. */
internal class OpenAiRealtimeProtocol(
    private val task: CloudCaptionTask,
    private val language: String,
) {
    private enum class Phase { CONNECTING, READY, FINISHING, TERMINAL }

    private var phase = Phase.CONNECTING
    private val resampler = OpenAiPcm16Resampler()
    private val pendingAsrItems = mutableSetOf<String>()
    private var unacknowledgedCommits = 0
    private var turnBytes = 0
    private var firstTurn = true
    private var firstSoundBytes = 0
    private var quietBytes = 0
    private var heardSpeech = false
    private var weakSignalBytes = 0
    private var hasSignal = false

    fun configuration(): String {
        val audio = if (task == CloudCaptionTask.TRANSLATE) {
            JSONObject().put("output", JSONObject().put("language", "ko"))
        } else {
            val transcription = JSONObject().put("model", "gpt-live-transcribe")
            if (language != "auto") {
                // The relay converts its existing singular hint to the provider's array.
                transcription.put("language", language)
            }
            JSONObject().put("input", JSONObject()
                .put("format", JSONObject().put("type", "audio/pcm").put("rate", 24_000))
                .put("transcription", transcription)
                .put("turn_detection", JSONObject.NULL))
        }
        val session = JSONObject().put("audio", audio)
        if (task == CloudCaptionTask.TRANSCRIBE) session.put("type", "transcription")
        return JSONObject().put("type", "session.update").put("session", session).toString()
    }

    fun receive(text: String): OpenAiProtocolUpdate {
        if (phase == Phase.TERMINAL) return OpenAiProtocolUpdate()
        if (text.length > MAX_PROVIDER_MESSAGE) return failure("upstream")
        val message = try {
            JSONObject(text)
        } catch (_: JSONException) {
            return failure("upstream")
        }
        val name = message.opt("type") as? String ?: return failure("upstream")
        if (name == "error") return failure(providerErrorCode(message.optJSONObject("error")))
        if (phase == Phase.CONNECTING) {
            if (name != "session.updated") return OpenAiProtocolUpdate()
            phase = Phase.READY
            return OpenAiProtocolUpdate(events = listOf(CloudCaptionEvent.Ready))
        }
        return if (task == CloudCaptionTask.TRANSLATE) receiveTranslation(name, message)
        else receiveRecognition(name, message)
    }

    fun offerPcm(bytes: ByteArray, length: Int): OpenAiProtocolUpdate {
        if (phase != Phase.READY) return OpenAiProtocolUpdate()
        if (length !in 2..MAX_PCM_FRAME || length > bytes.size || length % 2 != 0) {
            return failure("config")
        }
        val outbound = mutableListOf<String>()
        outbound.appendPcm(resampler.push(bytes, length))
        if (task == CloudCaptionTask.TRANSCRIBE) {
            advanceRecognitionTurn(bytes, length)
            // Leave time for the first result before the 8 s playback warning. Leading
            // silence and isolated quiet clicks do not consume this first-turn window.
            if (firstTurn) {
                firstSoundBytes = if (heardSpeech || weakSignalBytes > 0) firstSoundBytes + length else 0
            }
            if (quietBytes >= ASR_QUIET_BYTES || firstSoundBytes >= ASR_FIRST_TURN_BYTES ||
                turnBytes >= ASR_MAX_TURN_BYTES) {
                if (!commitRecognitionTurn(outbound)) return failure("upstream")
            }
        }
        return OpenAiProtocolUpdate(outbound)
    }

    fun finishInput(): OpenAiProtocolUpdate {
        if (phase != Phase.READY) return OpenAiProtocolUpdate()
        phase = Phase.FINISHING
        val outbound = mutableListOf<String>()
        if (task == CloudCaptionTask.TRANSLATE) {
            outbound.appendPcm(resampler.finish())
            outbound += wireEvent("session.close")
        } else if (!commitRecognitionTurn(outbound)) {
            return failure("upstream")
        }
        return OpenAiProtocolUpdate(outbound, recognitionClosedIfDrained())
    }

    private fun receiveTranslation(name: String, message: JSONObject): OpenAiProtocolUpdate = when (name) {
        "session.output_transcript.delta" -> delta(message, null)
        "session.closed" -> if (phase == Phase.FINISHING) {
            phase = Phase.TERMINAL
            OpenAiProtocolUpdate(events = listOf(CloudCaptionEvent.Closed))
        } else failure("connection")
        else -> OpenAiProtocolUpdate()
    }

    private fun receiveRecognition(name: String, message: JSONObject): OpenAiProtocolUpdate {
        when (name) {
            "input_audio_buffer.committed" -> {
                val id = itemId(message) ?: return failure("upstream")
                if (unacknowledgedCommits == 0 || !pendingAsrItems.add(id)) return failure("upstream")
                unacknowledgedCommits -= 1
                return OpenAiProtocolUpdate(events = listOf(CloudCaptionEvent.Committed(id)))
            }
            "conversation.item.input_audio_transcription.delta" -> {
                val id = itemId(message) ?: return failure("upstream")
                // Ignore late deltas after completion, including after the UI has evicted the line.
                if (id !in pendingAsrItems) return OpenAiProtocolUpdate()
                return delta(message, id)
            }
            "conversation.item.input_audio_transcription.completed" -> {
                val id = itemId(message) ?: return failure("upstream")
                val transcript = caption(message, "transcript") ?: return failure("upstream")
                if (!pendingAsrItems.remove(id)) return failure("upstream")
                return OpenAiProtocolUpdate(
                    events = listOf(CloudCaptionEvent.Final(transcript, id)) + recognitionClosedIfDrained()
                )
            }
            "conversation.item.input_audio_transcription.failed" ->
                return failure(providerErrorCode(message.optJSONObject("error")))
        }
        return OpenAiProtocolUpdate()
    }

    private fun advanceRecognitionTurn(bytes: ByteArray, length: Int) {
        turnBytes += length
        val energy = pcm16Energy(bytes, length)
        hasSignal = hasSignal || energy > 0L
        if (energy >= length / 2L * ASR_RMS_THRESHOLD_SQUARED) {
            heardSpeech = true
            quietBytes = 0
        } else if (heardSpeech) {
            quietBytes += length
        } else if (energy > 0L) {
            // Quiet continuous sound is not a series of pauses. Ignore isolated clicks.
            weakSignalBytes += length
            quietBytes = 0
        } else if (weakSignalBytes >= ASR_MIN_TURN_BYTES) {
            // Close a quiet turn only during already accepted digital silence. Never send
            // extra audio from pause/stop handlers or wait for the 12 s turn limit.
            quietBytes += length
        } else {
            weakSignalBytes = 0
        }
    }

    private fun commitRecognitionTurn(outbound: MutableList<String>): Boolean {
        if (turnBytes == 0) return true
        // A blocked playback stream can consist entirely of zero samples.
        if (!hasSignal) {
            resampler.finish()
            turnBytes = 0
            if (phase == Phase.READY) outbound += wireEvent("input_audio_buffer.clear")
            return true
        }
        if (unacknowledgedCommits + pendingAsrItems.size >= MAX_PENDING_TURNS) return false
        // A quick stop can leave a valid turn shorter than the provider's commit minimum.
        val padding = (ASR_MIN_TURN_BYTES - turnBytes).coerceAtLeast(0)
        if (padding > 0) outbound.appendPcm(resampler.push(ByteArray(padding), padding))
        outbound.appendPcm(resampler.finish())
        outbound += wireEvent("input_audio_buffer.commit")
        firstTurn = false
        firstSoundBytes = 0
        turnBytes = 0
        quietBytes = 0
        heardSpeech = false
        weakSignalBytes = 0
        hasSignal = false
        unacknowledgedCommits += 1
        return true
    }

    private fun recognitionClosedIfDrained(): List<CloudCaptionEvent> {
        if (task != CloudCaptionTask.TRANSCRIBE || phase != Phase.FINISHING ||
            unacknowledgedCommits != 0 || pendingAsrItems.isNotEmpty()) return emptyList()
        phase = Phase.TERMINAL
        return listOf(CloudCaptionEvent.Closed)
    }

    private fun MutableList<String>.appendPcm(pcm: ByteArray) {
        if (pcm.isEmpty()) return
        val name = if (task == CloudCaptionTask.TRANSLATE) "session.input_audio_buffer.append"
        else "input_audio_buffer.append"
        // Both event names are fixed and basic Base64 contains no quotes, backslashes or
        // line breaks. Avoid Android JSONStringer escaping '/' in every audio frame.
        val audio = Base64.getEncoder().encodeToString(pcm)
        add("""{"type":"$name","audio":"$audio"}""")
    }

    private fun delta(message: JSONObject, id: String?): OpenAiProtocolUpdate {
        val text = caption(message, "delta") ?: return failure("upstream")
        if (text.isEmpty()) return OpenAiProtocolUpdate()
        val elapsedMs = if (task == CloudCaptionTask.TRANSLATE) {
            // Older relays have no alignment data. Never coerce a string, float or null to zero.
            when (val value = message.opt("elapsed_ms")) {
                is Int -> value.toLong()
                is Long -> value
                else -> null
            }?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }
        } else null
        return OpenAiProtocolUpdate(events = listOf(CloudCaptionEvent.Delta(text, id, elapsedMs)))
    }

    private fun failure(code: String): OpenAiProtocolUpdate {
        phase = Phase.TERMINAL
        return OpenAiProtocolUpdate(events = listOf(CloudCaptionEvent.Error(code)))
    }

    private companion object {
        const val MAX_PROVIDER_MESSAGE = 128 * 1024
        const val MAX_CAPTION_LENGTH = 8_192
        const val MAX_PCM_FRAME = 6_400
        const val PCM_BYTES_PER_MILLISECOND = 32
        const val ASR_QUIET_BYTES = 550 * PCM_BYTES_PER_MILLISECOND
        const val ASR_FIRST_TURN_BYTES = 5_000 * PCM_BYTES_PER_MILLISECOND
        const val ASR_MAX_TURN_BYTES = 12_000 * PCM_BYTES_PER_MILLISECOND
        const val ASR_MIN_TURN_BYTES = 200 * PCM_BYTES_PER_MILLISECOND
        const val ASR_RMS_THRESHOLD_SQUARED = 240L * 240L
        const val MAX_PENDING_TURNS = 64

        fun wireEvent(name: String): String = JSONObject().put("type", name).toString()

        fun itemId(message: JSONObject): String? =
            (message.opt("item_id") as? String)?.takeIf { it.isNotBlank() && it.length <= 128 }

        fun caption(message: JSONObject, key: String): String? =
            (message.opt(key) as? String)?.takeIf { it.length <= MAX_CAPTION_LENGTH }

        fun providerErrorCode(error: JSONObject?): String = when (error?.opt("code")) {
            "model_not_found", "invalid_model", "permission_denied" -> "auth"
            "relay_auth" -> "auth"
            "relay_quota" -> "quota"
            "relay_no_caption" -> "no_caption"
            "relay_audio_wait" -> "audio_wait"
            "relay_config" -> "config"
            "relay_connection" -> "connection"
            "relay_server", "server_error" -> "server"
            "invalid_api_key", "invalid_authentication", "authentication_error", "unauthorized" -> "auth"
            "insufficient_quota", "rate_limit_exceeded", "credit_balance_exhausted", "quota_exceeded" -> "quota"
            else -> if (error?.opt("type") == "server_error") "server" else "upstream"
        }
    }
}
