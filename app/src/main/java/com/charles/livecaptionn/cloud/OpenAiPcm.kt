package com.charles.livecaptionn.cloud

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Streams mono little-endian PCM16 from 16 kHz to 24 kHz without resetting the phase between frames. */
internal class OpenAiPcm16Resampler {
    private var inputTick = 0L
    private var outputTick = 0L
    private var lastSample = 0

    fun push(bytes: ByteArray, length: Int): ByteArray {
        val input = ByteBuffer.wrap(bytes, 0, length).order(ByteOrder.LITTLE_ENDIAN)
        val maxSamples = (length / 2 * 3 + 1) / 2
        val output = ByteBuffer.allocate(maxSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
        while (input.hasRemaining()) {
            val sample = input.short.toInt()
            while (outputTick <= inputTick) {
                val fraction = (inputTick - outputTick) / 3.0
                val interpolated = sample + (lastSample - sample) * fraction
                output.putShort(interpolated.roundToInt().toShort())
                outputTick += 2
            }
            lastSample = sample
            inputTick += 3
        }
        return if (output.hasRemaining()) output.array().copyOf(output.position()) else output.array()
    }

    fun finish(): ByteArray {
        // A last fractional sample may still need a value when the input ends.
        if (outputTick >= inputTick) return ByteArray(0)
        outputTick += 2
        return byteArrayOf(lastSample.toByte(), (lastSample shr 8).toByte())
    }
}

internal fun pcm16Energy(bytes: ByteArray, length: Int): Long {
    val input = ByteBuffer.wrap(bytes, 0, length).order(ByteOrder.LITTLE_ENDIAN)
    var sum = 0L
    while (input.hasRemaining()) {
        val sample = input.short.toLong()
        sum += sample * sample
    }
    return sum
}
