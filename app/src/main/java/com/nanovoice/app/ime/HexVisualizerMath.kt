package com.nanovoice.app.ime

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure math helpers for the real voice-driven Hex dot-matrix visualizer.
 *
 * Kept free of Android framework dependencies so every column-history sample, vertical bar
 * falloff, silence-is-flat guarantee, edge fade, finalizing shimmer, and envelope step can
 * be verified directly by JVM unit tests.
 *
 * Design:
 * - Zero synthetic sine waves and zero secondary power compression (`VoiceAmplitudeMapper`
 *   already produces a single clean noise-gated perceptual energy in `[0f, 1f]`).
 * - Real-time center-outward scrolling amplitude history: each syllable blooms immediately
 *   at the center column (zero latency, full brightness) and ripples smoothly outward to
 *   both pill edges.
 * - During silence (`columnEnergy == 0f`), only the center row is softly lit as a calm,
 *   flat horizontal line; all other rows remain completely off (`0.0f`).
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
    const val IDLE_CENTER_INTENSITY = 0.24f

    // Inactive dot: dim gray (#383838) at ~40% alpha (0x66)
    const val INACTIVE_ALPHA = 0x66
    const val INACTIVE_RGB = 0x38
    const val INACTIVE_DOT_COLOR = (INACTIVE_ALPHA shl 24) or
        (INACTIVE_RGB shl 16) or
        (INACTIVE_RGB shl 8) or
        INACTIVE_RGB

    // Active peak dot: crisp pure white (#FFFFFF)
    const val ACTIVE_DOT_COLOR = 0xFFFFFFFF.toInt()

    private const val EDGE_FADE_SPAN = 0.14f
    private const val TIP_FALLOFF_ROWS = 0.72f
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
     * Computes dot illumination intensity in `[0f, 1f]` for grid cell `([row], [xNorm])` driven
     * purely by real audio [columnEnergy] in `[0f, 1f]`.
     *
     * - Silence (`columnEnergy == 0f`): center row renders at [IDLE_CENTER_INTENSITY] * edgeFade;
     *   all non-center rows are strictly `0.0f` (flat calm center line, zero fake motion).
     * - Speech (`columnEnergy > 0f`): illuminates symmetrically above and below the center row
     *   up to `halfHeight = columnEnergy * halfRows`, with smooth Hermite anti-aliased tip
     *   falloff so transitions between rows feel fluid without artificial stepping.
     */
    fun computeColumnDotIntensity(
        row: Int,
        rows: Int,
        columnEnergy: Float,
        xNorm: Float
    ): Float {
        if (rows <= 1) return edgeFade(xNorm)
        val e = columnEnergy.coerceIn(0f, 1f)
        val edge = edgeFade(xNorm)
        if (edge <= 0f) return 0f

        val halfRows = (rows - 1) * 0.5f
        val dist = abs(row - halfRows)
        val activeWeight = (e / 0.25f).coerceIn(0f, 1f)

        val rawIntensity = if (dist < 0.001f) {
            // Center row: calm dim line during silence, crisp full white on speech
            IDLE_CENTER_INTENSITY + (1f - IDLE_CENTER_INTENSITY) * activeWeight
        } else {
            val halfHeight = e * halfRows
            val verticalFill = if (dist <= halfHeight) {
                1f
            } else {
                val overshoot = dist - halfHeight
                val t = (1f - overshoot / TIP_FALLOFF_ROWS).coerceIn(0f, 1f)
                t * t * (3f - 2f * t)
            }
            if (verticalFill <= 0f) 0f else verticalFill * (0.45f + 0.55f * activeWeight)
        }

        return (rawIntensity * edge).coerceIn(0f, 1f)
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

        // Slight gamma lift makes mid-glow halos velvety smooth on OLED screens
        val curved = t.pow(0.88f)
        val alpha = (INACTIVE_ALPHA + (255 - INACTIVE_ALPHA) * curved).roundToInt().coerceIn(0, 255)
        val rgb = (INACTIVE_RGB + (255 - INACTIVE_RGB) * curved).roundToInt().coerceIn(0, 255)
        return (alpha shl 24) or (rgb shl 16) or (rgb shl 8) or rgb
    }
}
