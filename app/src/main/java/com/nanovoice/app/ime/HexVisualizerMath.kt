package com.nanovoice.app.ime

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure math helpers for the Hex-keyboard-style organic voice visualizer.
 * Kept free of Android framework dependencies so every curve, envelope, and physics step
 * can be verified directly by JVM unit tests.
 */
object HexVisualizerMath {

    const val REF_DT_60FPS = 1f / 60f
    const val RISE_ALPHA_60FPS = 0.35f
    const val DECAY_ALPHA_60FPS = 0.14f

    /**
     * Smooth symmetrical bell-curve (raised-cosine) envelope across [0, barCount - 1].
     * Center bar evaluates to 1.0; outer edge bars taper gracefully to 0.25.
     */
    fun bellEnvelope(index: Int, barCount: Int): Float {
        if (barCount <= 1) return 1f
        val u = normalizedPosition(index, barCount)
        val raisedCos = 0.5f * (1f + cos(PI.toFloat() * u.coerceIn(-1f, 1f)))
        return 0.25f + 0.75f * raisedCos
    }

    /**
     * Returns normalized position in [-1f, 1f] where 0f is the exact center of the bar array.
     */
    fun normalizedPosition(index: Int, barCount: Int): Float {
        if (barCount <= 1) return 0f
        val center = (barCount - 1) * 0.5f
        return ((index - center) / center).coerceIn(-1f, 1f)
    }

    /**
     * Computes the instantaneous target height in [0f, 1f] for a single bar given:
     * - [energy]: live audio amplitude in [0f, 1f]
     * - [phase]: continuous animation phase in radians
     *
     * Blends a subtle organic idle breathing wave (so pauses between words feel alive)
     * with a multi-harmonic traveling wave modulated by live speech energy and the bell envelope.
     */
    fun computeBarTarget(
        index: Int,
        barCount: Int,
        energy: Float,
        phase: Float
    ): Float {
        val clampedEnergy = energy.coerceIn(0f, 1f)
        val u = normalizedPosition(index, barCount)
        val absU = abs(u)
        val env = bellEnvelope(index, barCount)

        // Subtle organic breathing during pauses between words
        val breathOsc = 0.5f + 0.5f * sin(phase * 1.6f - absU * 2.8f)
        val breath = (0.05f + 0.045f * breathOsc) * env * (1f - clampedEnergy * 0.6f)

        // Multi-harmonic traveling ripple driven by live speech energy
        val primaryRipple = sin(phase * 3.8f - absU * 4.2f)
        val secondaryShimmer = sin(phase * 6.3f + u * 5.5f + 0.7f)
        val microRipple = cos(phase * 9.1f - absU * 7.8f + 1.3f)
        val waveMod = 0.74f +
            0.18f * primaryRipple +
            0.10f * secondaryShimmer +
            0.06f * microRipple

        val speech = clampedEnergy * waveMod * env
        return (breath + speech).coerceIn(0f, 1f)
    }

    /**
     * Frame-rate-independent asymmetric lerp step:
     * - Fast rise (~0.35 at 60fps) for crisp syllable attack
     * - Silky decay (~0.14 at 60fps) for fluid, pleasing falloff
     */
    fun stepBarLevel(
        current: Float,
        target: Float,
        dtSeconds: Float,
        riseAlpha60: Float = RISE_ALPHA_60FPS,
        decayAlpha60: Float = DECAY_ALPHA_60FPS
    ): Float {
        val cur = current.coerceIn(0f, 1f)
        val tgt = target.coerceIn(0f, 1f)
        val baseAlpha = if (tgt >= cur) riseAlpha60 else decayAlpha60
        val dtScale = (dtSeconds / REF_DT_60FPS).coerceIn(0.25f, 2.5f)
        val alpha = 1f - (1f - baseAlpha).pow(dtScale)
        return (cur + (tgt - cur) * alpha).coerceIn(0f, 1f)
    }

    /**
     * Computes modulated ARGB color for an active mint bar (#3DDC97) based on its current height:
     * - Resting bars are softly translucent (~37% alpha) so pauses feel restrained on dark OLED.
     * - Taller bars rise smoothly to 100% alpha with a subtle mint-white luminance lift on peaks.
     */
    fun modulatedMintColor(level: Float): Int {
        val l = level.coerceIn(0f, 1f)
        val alpha = (95f + 160f * l.pow(0.75f)).roundToInt().coerceIn(0, 255)
        val highlight = (l * l) * 0.22f
        val r = (0x3D + ((0xD8 - 0x3D) * highlight)).roundToInt().coerceIn(0, 255)
        val g = (0xDC + ((0xFF - 0xDC) * highlight)).roundToInt().coerceIn(0, 255)
        val b = (0x97 + ((0xEE - 0x97) * highlight)).roundToInt().coerceIn(0, 255)
        return (alpha shl 24) or (r shl 16) or (g shl 8) or b
    }
}
