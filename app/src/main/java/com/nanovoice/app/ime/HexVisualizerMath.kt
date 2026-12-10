package com.nanovoice.app.ime

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure math helpers for the Hex Android-style dot-matrix oscilloscope voice visualizer.
 * Kept free of Android framework dependencies so every wave curve, Gaussian vertical falloff,
 * edge fade, finalizing shimmer, and physics step can be verified directly by JVM unit tests.
 */
object HexVisualizerMath {

    const val DOT_ROWS = 7
    const val MIN_DOT_COLS = 24
    const val MAX_DOT_COLS = 64

    const val REF_DT_60FPS = 1f / 60f
    const val RISE_ALPHA_60FPS = 0.44f
    const val DECAY_ALPHA_60FPS = 0.16f

    // Inactive dot: dim gray (#383838) at ~40% alpha (0x66)
    const val INACTIVE_ALPHA = 0x66
    const val INACTIVE_RGB = 0x38
    const val INACTIVE_DOT_COLOR = (INACTIVE_ALPHA shl 24) or
        (INACTIVE_RGB shl 16) or
        (INACTIVE_RGB shl 8) or
        INACTIVE_RGB

    // Active peak dot: crisp pure white (#FFFFFF)
    const val ACTIVE_DOT_COLOR = 0xFFFFFFFF.toInt()

    private const val TWO_PI = (PI * 2.0).toFloat()
    private const val EDGE_FADE_SPAN = 0.14f
    private const val IDLE_WAVE_AMPLITUDE = 0.13f
    private const val SPEECH_GAIN_EXPONENT = 0.72f
    private const val BASE_GAUSSIAN_SIGMA = 0.62f
    private const val SPEECH_SIGMA_BOOST = 0.18f

    /**
     * Auto-calculates an even-spaced dot-matrix column count (~46–56 on standard phone widths)
     * from the drawable inner width and height of the pill container.
     */
    fun computeColumnCount(
        usableWidthPx: Float,
        usableHeightPx: Float,
        rows: Int = DOT_ROWS
    ): Int {
        if (usableWidthPx <= 0f || usableHeightPx <= 0f || rows <= 1) return 48
        val rowPitch = usableHeightPx / (rows - 1).toFloat()
        val colPitch = rowPitch * 1.06f
        val cols = (usableWidthPx / colPitch).roundToInt() + 1
        return cols.coerceIn(MIN_DOT_COLS, MAX_DOT_COLS)
    }

    /**
     * Smooth cubic Hermite horizontal edge fade in [0f, 1f]:
     * tapers gently to 0 at the far left (xNorm = 0) and far right (xNorm = 1) of the pill
     * while staying 1.0 across the interior [0.14, 0.86].
     */
    fun edgeFade(xNorm: Float): Float {
        val x = xNorm.coerceIn(0f, 1f)
        val edgeDist = min(x, 1f - x)
        val t = (edgeDist / EDGE_FADE_SPAN).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Smooth horizontal amplitude envelope in [0f, 1f]:
     * stays high across the center ~75% of the pill so speech fills the matrix richly,
     * and tapers smoothly to 0 at both ends.
     */
    fun waveEnvelope(xNorm: Float): Float {
        val x = xNorm.coerceIn(0f, 1f)
        val s = sin(PI.toFloat() * x).coerceAtLeast(0f)
        return s.pow(0.45f)
    }

    /**
     * Applies perceptual speech sensitivity lift in [0f, 1f] so everyday conversational speech
     * (typically 0.45..0.85 from VoiceAmplitudeMapper) drives the wave across nearly all 7 rows.
     */
    fun driveSpeechEnergy(energy: Float): Float {
        val e = energy.coerceIn(0f, 1f)
        if (e <= 0f) return 0f
        return e.pow(SPEECH_GAIN_EXPONENT).coerceIn(0f, 1f)
    }

    /**
     * Evaluates the continuous multi-harmonic oscilloscope curve Y in [-1f, 1f] at horizontal
     * normalized coordinate [xNorm] in [0f, 1f]:
     * - 0f is the center row; -1f is the top row; +1f is the bottom row.
     * - During silence ([energy] == 0f), produces a gentle, pleasant low-amplitude traveling ripple.
     * - During conversational speech, drives fluid traveling harmonics across nearly all 7 rows.
     */
    fun computeWaveY(
        xNorm: Float,
        energy: Float,
        phase: Float
    ): Float {
        val x = xNorm.coerceIn(0f, 1f)
        val driven = driveSpeechEnergy(energy)
        val env = waveEnvelope(x)

        // Blend idle ripple amplitude with high-sensitivity speech amplitude
        val amplitude = (IDLE_WAVE_AMPLITUDE + (1f - IDLE_WAVE_AMPLITUDE) * driven) * env

        // Three incommensurate traveling sine harmonics for a fluid, organic oscilloscope wave
        val h1 = 0.56f * sin(x * 2.35f * TWO_PI - phase * 1.00f)
        val h2 = 0.29f * sin(x * 4.25f * TWO_PI - phase * 1.62f + 1.15f)
        val h3 = 0.15f * sin(x * 6.80f * TWO_PI + phase * 1.28f + 2.40f)

        val rawWave = (h1 + h2 + h3) * 1.12f
        return (rawWave * amplitude).coerceIn(-1f, 1f)
    }

    /**
     * Computes dot illumination intensity in [0f, 1f] for a specific grid cell ([row], [xNorm])
     * given the column's continuous curve [waveY] in [-1f, 1f] and live [energy] in [0f, 1f].
     *
     * Uses smooth Gaussian vertical distance falloff so the wave glides fluidly between dot rows
     * with zero harsh stepping, combined with horizontal edge fade.
     */
    fun computeDotIntensity(
        row: Int,
        rows: Int,
        waveY: Float,
        xNorm: Float,
        energy: Float
    ): Float {
        if (rows <= 1) return edgeFade(xNorm)
        val halfRows = (rows - 1) * 0.5f
        val yRow = halfRows + waveY.coerceIn(-1f, 1f) * halfRows
        val dy = row - yRow

        val driven = driveSpeechEnergy(energy)
        val sigma = BASE_GAUSSIAN_SIGMA + SPEECH_SIGMA_BOOST * driven
        val gaussian = exp(-(dy * dy) / (2f * sigma * sigma))

        // Subtle brightness lift during active speech while keeping idle ripple crisp and readable
        val brightness = 0.72f + 0.28f * driven
        return (gaussian * edgeFade(xNorm) * brightness).coerceIn(0f, 1f)
    }

    /**
     * Computes dot illumination intensity in [0f, 1f] for the gentle traveling finalizing shimmer
     * shown after tapping Done (✓) until finalization completes.
     */
    fun computeFinalizingDotIntensity(
        col: Int,
        cols: Int,
        row: Int,
        rows: Int,
        phase: Float
    ): Float {
        if (cols <= 1 || rows <= 1) return 0.5f
        val xNorm = (col.toFloat() / (cols - 1).toFloat()).coerceIn(0f, 1f)
        val halfRows = (rows - 1) * 0.5f
        val dy = row - halfRows

        // Smooth left-to-right sweeping spotlight across [-0.22, 1.22]
        val cycleSpan = 1.44f
        val rawShift = (phase * 0.36f) % cycleSpan
        val positiveShift = if (rawShift < 0f) rawShift + cycleSpan else rawShift
        val pulseCenter = positiveShift - 0.22f

        val dx = xNorm - pulseCenter
        val horizontalPulse = exp(-(dx * dx) / (2f * 0.14f * 0.14f))

        // Gentle vertical bloom as the pulse sweeps across the center row
        val sigmaY = 0.52f + 0.45f * horizontalPulse
        val verticalGaussian = exp(-(dy * dy) / (2f * sigmaY * sigmaY))

        val intensity = verticalGaussian * (0.18f + 0.78f * horizontalPulse) * edgeFade(xNorm)
        return intensity.coerceIn(0f, 1f)
    }

    /**
     * Frame-rate-independent asymmetric lerp step:
     * - Fast rise (~0.44 at 60fps) for crisp syllable attack
     * - Silky decay (~0.16 at 60fps) for smooth, pleasing falloff
     */
    fun stepLevel(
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
     * Blends between the subtle dim gray inactive grid dot (#383838 at ~40% alpha)
     * and crisp white (#FFFFFF at 100% alpha) based on [intensity] in [0f, 1f].
     * Pure integer math with zero allocations.
     */
    fun blendDotColor(intensity: Float): Int {
        val t = intensity.coerceIn(0f, 1f)
        if (t <= 0.005f) return INACTIVE_DOT_COLOR
        if (t >= 0.995f) return ACTIVE_DOT_COLOR

        // Slight gamma lift makes mid-glow Gaussian halos velvety smooth on OLED screens
        val curved = t.pow(0.88f)
        val alpha = (INACTIVE_ALPHA + (255 - INACTIVE_ALPHA) * curved).roundToInt().coerceIn(0, 255)
        val rgb = (INACTIVE_RGB + (255 - INACTIVE_RGB) * curved).roundToInt().coerceIn(0, 255)
        return (alpha shl 24) or (rgb shl 16) or (rgb shl 8) or rgb
    }
}
