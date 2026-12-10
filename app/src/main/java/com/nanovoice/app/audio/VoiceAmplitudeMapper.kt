package com.nanovoice.app.audio

import kotlin.math.exp
import kotlin.math.log10

/**
 * Perceptual, noise-gated dBFS-to-visual amplitude mapping for live voice visualizers.
 *
 * Key design choices:
 * - **Adaptive noise floor ([AdaptiveTracker]):** tracks ambient room noise in dBFS (adapting
 *   downward quickly in quiet rooms and upward slowly in noisy rooms, without letting brief
 *   speech bursts drag the floor up) and applies a clean [SPEECH_GATE_MARGIN_DB] gate above
 *   the floor so silence and room hum map strictly to `0.0f`.
 * - **Single perceptual curve (no double power compression):** dBFS is already logarithmic
 *   (perceptual), so mapping `[gateDb, gateDb + DYNAMIC_SPAN_DB]` linearly into `[0, 0.85]`
 *   with a C1-smooth soft-knee ceiling up to `1.0` preserves crisp dynamic contrast between
 *   silence (`0.0`), soft speech (`~0.25–0.45`), normal speech (`~0.55–0.80`), and loud peaks
 *   (`~0.90–0.99`).
 */
object VoiceAmplitudeMapper {

    /** Initial/default ambient room noise floor estimate in dBFS. */
    const val INITIAL_NOISE_FLOOR_DB = -45f

    /** Speech must rise at least this many dB above the noise floor to open the visualizer gate. */
    const val SPEECH_GATE_MARGIN_DB = 7.5f

    /** Default stateless speech gate threshold in dBFS ([INITIAL_NOISE_FLOOR_DB] + [SPEECH_GATE_MARGIN_DB]). */
    const val NOISE_FLOOR_DB = INITIAL_NOISE_FLOOR_DB + SPEECH_GATE_MARGIN_DB // -37.5 dBFS

    /** Dynamic range above the speech gate before soft-knee ceiling compression (~28 dB). */
    const val DYNAMIC_SPAN_DB = 28f

    /** Clamps for the adaptive noise floor estimator. */
    const val MIN_ADAPTIVE_FLOOR_DB = -65f
    const val MAX_ADAPTIVE_FLOOR_DB = -26f

    /** Snappy syllable attack and clean pause decay at 50 Hz (20 ms frames). */
    const val DEFAULT_ATTACK_ALPHA = 0.80f
    const val DEFAULT_DECAY_ALPHA = 0.38f

    private const val SOFT_KNEE_START = 0.85f
    private const val SOFT_KNEE_K = 6.67f
    private const val ZERO_SNAP_EPSILON = 0.008f

    /**
     * Converts linear PCM RMS in [0, 1] to dBFS (clamped at -120 dBFS for zero/invalid input).
     */
    fun rmsToDb(rms: Float): Float {
        if (!rms.isFinite() || rms <= 1e-6f) return -120f
        return (20.0 * log10(rms.toDouble())).toFloat()
    }

    /**
     * Stateless conversion of linear PCM RMS in [0, 1] to visual level in [0, 1] using the
     * default noise floor ([INITIAL_NOISE_FLOOR_DB]).
     */
    fun rmsToVisualAmplitude(rms: Float): Float {
        if (!rms.isFinite() || rms <= 1e-6f) return 0f
        return dbToVisualAmplitude(rmsToDb(rms), noiseFloorDb = INITIAL_NOISE_FLOOR_DB)
    }

    /**
     * Maps a dBFS value to a normalized visual level in [0, 1] relative to [noiseFloorDb]:
     * - `<= noiseFloorDb + SPEECH_GATE_MARGIN_DB` -> `0.0f` (clean silence / room noise gate)
     * - `gateDb .. gateDb + 23.8 dB` -> linear perceptual dB scaling in `(0.0, 0.85]`
     * - above soft-knee -> C1-smooth asymptotic compression approaching `1.0f`
     */
    fun dbToVisualAmplitude(
        db: Float,
        noiseFloorDb: Float = INITIAL_NOISE_FLOOR_DB
    ): Float {
        if (!db.isFinite() || !noiseFloorDb.isFinite()) return 0f
        val gateDb = noiseFloorDb + SPEECH_GATE_MARGIN_DB
        val aboveGate = db - gateDb
        if (aboveGate <= 0f) return 0f
        val raw = aboveGate / DYNAMIC_SPAN_DB
        return if (raw <= SOFT_KNEE_START) {
            raw.coerceIn(0f, 1f)
        } else {
            val excess = raw - SOFT_KNEE_START
            val compressed = SOFT_KNEE_START + (1f - SOFT_KNEE_START) * (1f - exp(-excess * SOFT_KNEE_K))
            compressed.coerceIn(0f, 1f)
        }
    }

    /**
     * Asymmetric attack/decay envelope follower: snappy rise on syllable onset, clean fast
     * decay to exact `0.0f` during pauses.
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
        val next = (prev + (tgt - prev) * alpha).coerceIn(0f, 1f)
        return if (tgt == 0f && next < ZERO_SNAP_EPSILON) 0f else next
    }

    /**
     * Per-session adaptive noise floor & speech-gated amplitude tracker (designed for ~20 ms
     * PCM frames at 50 Hz).
     *
     * - Drops quickly (`DOWNWARD_ALPHA = 0.15`) when the room is quieter than the current estimate.
     * - Rises gently when ambient noise is slightly higher (`MAX_AMBIENT_UPWARD_DB = 0.10 dB/frame`,
     *   ~5 dB/sec), and creeps only minimally during active speech (`MAX_SPEECH_UPWARD_DB = 0.03 dB/frame`,
     *   ~1.5 dB/sec) so continuous speech never raises the floor enough to eat quiet syllables.
     */
    class AdaptiveTracker(
        initialFloorDb: Float = INITIAL_NOISE_FLOOR_DB
    ) {
        var noiseFloorDb: Float = initialFloorDb.coerceIn(MIN_ADAPTIVE_FLOOR_DB, MAX_ADAPTIVE_FLOOR_DB)
            private set

        var smoothedAmplitude: Float = 0f
            private set

        fun reset(initialFloorDb: Float = INITIAL_NOISE_FLOOR_DB) {
            noiseFloorDb = initialFloorDb.coerceIn(MIN_ADAPTIVE_FLOOR_DB, MAX_ADAPTIVE_FLOOR_DB)
            smoothedAmplitude = 0f
        }

        /** Processes a 20 ms frame's linear PCM RMS and returns the smoothed visual amplitude in [0, 1]. */
        fun processRms(rms: Float): Float {
            if (!rms.isFinite() || rms <= 1e-6f) {
                // Pure digital zero: settle amplitude cleanly without crashing the floor to -120 dB
                smoothedAmplitude = smooth(smoothedAmplitude, 0f)
                return smoothedAmplitude
            }
            return processDb(rmsToDb(rms))
        }

        /** Processes a 20 ms frame's dBFS level and returns the smoothed visual amplitude in [0, 1]. */
        fun processDb(db: Float): Float {
            if (!db.isFinite()) {
                smoothedAmplitude = smooth(smoothedAmplitude, 0f)
                return smoothedAmplitude
            }

            // Update adaptive ambient noise floor before gating
            val clampedInput = db.coerceIn(MIN_ADAPTIVE_FLOOR_DB, 0f)
            if (clampedInput < noiseFloorDb) {
                // Fast downward adaptation into quiet rooms
                noiseFloorDb += (clampedInput - noiseFloorDb) * DOWNWARD_ALPHA
            } else {
                val delta = clampedInput - noiseFloorDb
                val maxStep = if (delta <= SPEECH_GATE_MARGIN_DB) {
                    MAX_AMBIENT_UPWARD_DB
                } else {
                    MAX_SPEECH_UPWARD_DB
                }
                noiseFloorDb += minOf(delta * UPWARD_ALPHA, maxStep)
            }
            noiseFloorDb = noiseFloorDb.coerceIn(MIN_ADAPTIVE_FLOOR_DB, MAX_ADAPTIVE_FLOOR_DB)

            val rawVisual = dbToVisualAmplitude(db, noiseFloorDb = noiseFloorDb)
            smoothedAmplitude = smooth(smoothedAmplitude, rawVisual)
            return smoothedAmplitude
        }

        companion object {
            private const val DOWNWARD_ALPHA = 0.15f
            private const val UPWARD_ALPHA = 0.04f
            private const val MAX_AMBIENT_UPWARD_DB = 0.10f
            private const val MAX_SPEECH_UPWARD_DB = 0.03f
        }
    }
}
