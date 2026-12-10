package com.nanovoice.app.audio

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/**
 * Perceptual dBFS-to-visual amplitude mapping for live voice visualizers.
 *
 * Phone microphones (especially Android's VOICE_RECOGNITION audio source) typically produce
 * quiet-room noise around -60 to -52 dBFS and normal conversational speech between -40 and -16 dBFS.
 * Mapping [-52 dB, -14 dB] through a gentle power lift and C1-smooth soft-knee ceiling makes
 * everyday speech drive the visualizer across its full dynamic range without flat-topping on peaks.
 */
object VoiceAmplitudeMapper {

    const val NOISE_FLOOR_DB = -52f
    const val SPEECH_PEAK_DB = -14f
    const val DEFAULT_ATTACK_ALPHA = 0.65f
    const val DEFAULT_DECAY_ALPHA = 0.25f

    private const val SOFT_KNEE_START = 0.85f
    private const val POWER_EXPONENT = 0.85f
    private const val SOFT_KNEE_K = 6.75f

    /**
     * Converts linear PCM RMS in [0, 1] to a perceptually scaled visual level in [0, 1].
     */
    fun rmsToVisualAmplitude(rms: Float): Float {
        if (!rms.isFinite() || rms <= 1e-6f) return 0f
        val db = (20.0 * log10(rms.toDouble())).toFloat()
        return dbToVisualAmplitude(db)
    }

    /**
     * Maps dBFS value to a normalized visual level in [0, 1]:
     * - <= -52 dB -> 0.0 (silence / room noise floor)
     * - -52 dB .. -14 dB -> responsive power-lifted curve
     * - > ~-19.7 dB -> soft-knee compression asymptotically approaching 1.0
     */
    fun dbToVisualAmplitude(db: Float): Float {
        if (!db.isFinite() || db <= NOISE_FLOOR_DB) return 0f
        val span = SPEECH_PEAK_DB - NOISE_FLOOR_DB
        val raw = (db - NOISE_FLOOR_DB) / span
        if (raw <= 0f) return 0f
        return if (raw <= SOFT_KNEE_START) {
            raw.pow(POWER_EXPONENT).coerceIn(0f, 1f)
        } else {
            val kneeBase = SOFT_KNEE_START.pow(POWER_EXPONENT)
            val excess = raw - SOFT_KNEE_START
            val compressed = kneeBase + (1f - kneeBase) * (1f - exp(-excess * SOFT_KNEE_K))
            compressed.coerceIn(0f, 1f)
        }
    }

    /**
     * Asymmetric attack/decay envelope follower: fast rise on speech onset, smooth fall on pauses.
     */
    fun smooth(
        previous: Float,
        target: Float,
        attackAlpha: Float = DEFAULT_ATTACK_ALPHA,
        decayAlpha: Float = DEFAULT_DECAY_ALPHA
    ): Float {
        val prev = previous.coerceIn(0f, 1f)
        val tgt = target.coerceIn(0f, 1f)
        val alpha = if (tgt >= prev) attackAlpha else decayAlpha
        return (prev + (tgt - prev) * alpha).coerceIn(0f, 1f)
    }
}
