package com.nanovoice.app.ime

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure math helpers for the voice-reactive S-shaped Hex dot-matrix oscilloscope visualizer.
 *
 * Kept free of Android framework dependencies so every center-outward amplitude history sample,
 * S-curve carrier evaluation, single-line Gaussian vertical falloff, silence-is-flat guarantee,
 * edge fade, finalizing shimmer, and envelope step can be verified directly by JVM unit tests.
 *
 * Design (best of v2.4.0 + v2.4.1):
 * - Uses `VoiceAmplitudeMapper`'s adaptive noise-gated energy directly (no secondary power lift).
 * - Real-time center-outward scrolling amplitude history: each spoken syllable sends a wave
 *   packet of amplitude outward from the center toward both pill edges.
 * - Single thin S-shaped oscilloscope curve `waveY(c) in [-1f, +1f]` modulated by each column's
 *   real voice amplitude and rendered with tight Gaussian vertical falloff (1–2 dots thick,
 *   never a thick filled vertical bar).
 * - During silence (`columnEnergy == 0f`), `waveY == 0f` strictly, flattening into a calm,
 *   softly lit horizontal center line with zero fake idle bouncing.
 */
object HexVisualizerMath {

    const val DOT_ROWS = 7
    const val MIN_DOT_COLS = 24
    const val MAX_DOT_COLS = 64

    /** Ring-buffer capacity for center-outward real audio slices (covers MAX_DOT_COLS / 2 + margin). */
    const val HISTORY_CAPACITY = 40

    /** Duration represented by one column step (~45.5 Hz, matching 20 ms PCM frames cleanly). */
    const val HISTORY_STEP_SECONDS = 0.022f

    const val REF_DT_60FPS = 1f / 60f
    const val RISE_ALPHA_60FPS = 0.72f
    const val DECAY_ALPHA_60FPS = 0.28f

    /** Subtle calm center-row brightness during silence so the mic feels awake without bouncing. */
    const val IDLE_CENTER_INTENSITY = 0.26f

    /** Tight Gaussian vertical sigma for a crisp 1–2 dot thick S-curve during active speech. */
    const val WAVE_GAUSSIAN_SIGMA = 0.60f

    /** Tighter vertical sigma during silence so non-center rows stay virtually dark. */
    const val SILENT_GAUSSIAN_SIGMA = 0.36f

    /** Carrier phase velocity (rad/s): gentle when silent, fluid and organic while speaking. */
    const val IDLE_PHASE_SPEED = 0.8f
    const val SPEECH_PHASE_SPEED = 8.2f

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
    private const val ZERO_SNAP_EPSILON = 0.006f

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
     * Phase advance rate in radians per second coupled to live speech energy:
     * gentle while silent, fluid and responsive while speaking.
     */
    fun phaseSpeed(energy: Float): Float {
        val e = energy.coerceIn(0f, 1f)
        return IDLE_PHASE_SPEED + SPEECH_PHASE_SPEED * e
    }

    /**
     * Samples the real-audio energy history at fractional [ageSlots] >= 0 with linear
     * interpolation for silky 60/90/120fps scrolling:
     * - `ageSlots == 0f` -> [liveEnergy] (newest real audio right at the center)
     * - `ageSlots == 1f` -> `history[0]` (most recently committed 22 ms audio slice)
     * - `ageSlots == k + 1f` -> `history[k]`
     */
    fun sampleHistoryEnergy(
        history: FloatArray,
        historySize: Int,
        liveEnergy: Float,
        ageSlots: Float
    ): Float {
        val live = liveEnergy.coerceIn(0f, 1f)
        if (historySize <= 0 || ageSlots <= 0f) return live

        if (ageSlots < 1f) {
            val h0 = history[0].coerceIn(0f, 1f)
            return (live + (h0 - live) * ageSlots).coerceIn(0f, 1f)
        }

        val histPos = ageSlots - 1f
        val i0 = floor(histPos).toInt()
        if (i0 >= historySize) return 0f
        val v0 = history[i0].coerceIn(0f, 1f)
        val i1 = i0 + 1
        if (i1 >= historySize) return v0
        val v1 = history[i1].coerceIn(0f, 1f)
        val frac = (histPos - i0).coerceIn(0f, 1f)
        return (v0 + (v1 - v0) * frac).coerceIn(0f, 1f)
    }

    /**
     * Populates [outColumns] (for `0 until cols`) with the center-outward radiating real-audio
     * energy profile. Newest speech blooms immediately at the center (`xNorm = 0.5`) and
     * travels symmetrically outward toward both edges as [subStepFrac] advances in `[0f, 1f)`.
     */
    fun computeCenterOutwardColumns(
        cols: Int,
        history: FloatArray,
        historySize: Int,
        liveEnergy: Float,
        subStepFrac: Float,
        outColumns: FloatArray
    ) {
        if (cols <= 0) return
        val clampedCols = min(cols, outColumns.size)
        val centerCol = (clampedCols - 1) * 0.5f
        val frac = subStepFrac.coerceIn(0f, 1f)

        for (c in 0 until clampedCols) {
            val distFromCenter = abs(c - centerCol)
            val ageSlots = (distFromCenter - frac).coerceAtLeast(0f)
            outColumns[c] = sampleHistoryEnergy(
                history = history,
                historySize = historySize,
                liveEnergy = liveEnergy,
                ageSlots = ageSlots
            )
        }
    }

    /**
     * Evaluates the single continuous S-shaped oscilloscope curve height `waveY in [-1f, +1f]`
     * at horizontal coordinate [xNorm] in `[0f, 1f]`, modulated by this column's real voice
     * amplitude [columnEnergy] in `[0f, 1f]` and traveling [phase]:
     * - `0f` is the center row; `-1f` is the top row; `+1f` is the bottom row.
     * - During silence (`columnEnergy <= 0f`), returns strictly `0f` (completely flat center line).
     * - During speech (`columnEnergy > 0f`), multiplies the real voice amplitude and smooth
     *   horizontal `edgeFade(xNorm)` by a fluid 2-harmonic S-shaped traveling carrier wave.
     */
    fun computeWaveY(
        xNorm: Float,
        columnEnergy: Float,
        phase: Float
    ): Float {
        val amp = columnEnergy.coerceIn(0f, 1f)
        if (amp <= 0f) return 0f

        val x = xNorm.coerceIn(0f, 1f)
        val edge = edgeFade(x)
        if (edge <= 0f) return 0f

        // Smooth S-shaped traveling carrier: primary sine + subtle 2nd harmonic
        val h1 = 0.76f * sin(x * 2.15f * TWO_PI - phase)
        val h2 = 0.24f * sin(x * 3.85f * TWO_PI - phase * 1.55f + 1.10f)
        val carrier = (h1 + h2) * 1.08f

        return (amp * carrier * edge).coerceIn(-1f, 1f)
    }

    /**
     * Computes dot illumination intensity in `[0f, 1f]` for grid cell `([row], [xNorm])` along
     * the single thin S-shaped curve [waveY] in `[-1f, +1f]`, given this column's real voice
     * energy [columnEnergy] in `[0f, 1f]`.
     *
     * Uses tight Gaussian vertical falloff (`exp(-dy^2 / (2 * sigma^2))`) centered at `yRow`
     * so only the 1–2 dots closest to the S-curve illuminate (never a filled vertical bar).
     * During silence (`columnEnergy == 0f`, `waveY == 0f`), only the center row glows softly
     * at [IDLE_CENTER_INTENSITY] * edgeFade while non-center rows stay near-zero.
     */
    fun computeWaveDotIntensity(
        row: Int,
        rows: Int,
        waveY: Float,
        columnEnergy: Float,
        xNorm: Float
    ): Float {
        if (rows <= 1) return edgeFade(xNorm)
        val edge = edgeFade(xNorm)
        if (edge <= 0f) return 0f

        val e = columnEnergy.coerceIn(0f, 1f)
        val activeWeight = (e / 0.25f).coerceIn(0f, 1f)

        val halfRows = (rows - 1) * 0.5f
        val yRow = halfRows + waveY.coerceIn(-1f, 1f) * halfRows
        val dy = row - yRow

        val sigma = SILENT_GAUSSIAN_SIGMA + (WAVE_GAUSSIAN_SIGMA - SILENT_GAUSSIAN_SIGMA) * activeWeight
        val gaussian = exp(-(dy * dy) / (2f * sigma * sigma))

        val brightness = IDLE_CENTER_INTENSITY + (1f - IDLE_CENTER_INTENSITY) * activeWeight
        return (gaussian * brightness * edge).coerceIn(0f, 1f)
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
     * - Snappy rise (~0.72 at 60fps) for immediate syllable attack (~25 ms)
     * - Clean fast decay (~0.28 at 60fps) snapping cleanly to exact `0.0f` during pauses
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
        val next = (cur + (tgt - cur) * alpha).coerceIn(0f, 1f)
        return if (tgt == 0f && next < ZERO_SNAP_EPSILON) 0f else next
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
