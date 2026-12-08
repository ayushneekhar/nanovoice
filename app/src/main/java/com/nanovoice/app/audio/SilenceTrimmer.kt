package com.nanovoice.app.audio

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Lightweight energy/RMS silence trimmer for 16 kHz mono float32 waveforms.
 * Strips leading and trailing silence while retaining a small acoustic margin
 * so initial/final consonants are never clipped.
 */
object SilenceTrimmer {
    const val DEFAULT_SAMPLE_RATE = 16000
    const val DEFAULT_FRAME_SAMPLES = 320 // 20 ms at 16 kHz
    const val DEFAULT_RMS_THRESHOLD = 0.008f
    const val DEFAULT_MARGIN_SAMPLES = 2400 // 150 ms padding on each side
    const val MIN_VALID_SAMPLES = 320 // 2 feature frames (20 ms)

    fun computeRms(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset): Float {
        if (length <= 0) return 0f
        var sumSq = 0.0
        val end = min(samples.size, offset + length)
        for (i in offset until end) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        return sqrt(sumSq / (end - offset)).toFloat()
    }

    /**
     * Trims leading and trailing low-energy frames.
     * Returns an empty array if no frame exceeds [rmsThreshold].
     */
    fun trim(
        samples: FloatArray,
        rmsThreshold: Float = DEFAULT_RMS_THRESHOLD,
        frameSamples: Int = DEFAULT_FRAME_SAMPLES,
        marginSamples: Int = DEFAULT_MARGIN_SAMPLES
    ): FloatArray {
        if (samples.size < MIN_VALID_SAMPLES) return FloatArray(0)

        var firstSpeechSample = -1
        var lastSpeechEnd = -1

        var offset = 0
        while (offset < samples.size) {
            val len = min(frameSamples, samples.size - offset)
            val rms = computeRms(samples, offset, len)
            if (rms >= rmsThreshold) {
                if (firstSpeechSample == -1) {
                    firstSpeechSample = offset
                }
                lastSpeechEnd = offset + len
            }
            offset += frameSamples
        }

        if (firstSpeechSample == -1) {
            return FloatArray(0)
        }

        val start = max(0, firstSpeechSample - marginSamples)
        val end = min(samples.size, lastSpeechEnd + marginSamples)
        if (end - start < MIN_VALID_SAMPLES) {
            val fallbackEnd = min(samples.size, start + MIN_VALID_SAMPLES)
            val fallbackStart = max(0, fallbackEnd - MIN_VALID_SAMPLES)
            return samples.copyOfRange(fallbackStart, fallbackEnd)
        }
        return samples.copyOfRange(start, end)
    }
}
