package com.nanovoice.app.ime

import kotlin.math.abs

/**
 * Pure-Kotlin 2D trackpad cursor controller for Spacebar Cursor Mode (iOS trackpad feel).
 *
 * Maintains independent horizontal (X) and vertical (Y) drag accumulators once cursor mode is
 * active, with:
 * - Crisp horizontal character stepping ([HORIZONTAL_STEP_DP] per char -> DPAD_LEFT / DPAD_RIGHT)
 * - Deliberate vertical line stepping ([VERTICAL_STEP_DP] per line -> DPAD_UP / DPAD_DOWN)
 * - Light dominant-axis damping + orthogonal hysteresis so slight vertical wobble during fast
 *   horizontal scrubbing does not accidentally jump lines (and slight horizontal wobble during
 *   vertical line scrolling does not accidentally drift sideways), while intentional diagonal
 *   movement moves smoothly along both axes.
 */
class SpacebarTrackpadController(
    private val horizontalStepDp: Float = HORIZONTAL_STEP_DP,
    private val verticalStepDp: Float = VERTICAL_STEP_DP,
    private val activationHorizontalDp: Float = ACTIVATION_HORIZONTAL_DP,
    private val activationVerticalDp: Float = ACTIVATION_VERTICAL_DP,
    private val axisDominanceRatio: Float = AXIS_DOMINANCE_RATIO,
    private val crossAxisDamping: Float = CROSS_AXIS_DAMPING,
    private val crossAxisStepDecay: Float = CROSS_AXIS_STEP_DECAY,
    private val orthogonalHysteresisFactor: Float = ORTHOGONAL_HYSTERESIS_FACTOR
) {

    enum class Axis {
        NONE,
        HORIZONTAL,
        VERTICAL
    }

    /**
     * Discrete cursor steps emitted by a single move update.
     * - [horizontalSteps]: `> 0` = right (`KEYCODE_DPAD_RIGHT`), `< 0` = left (`KEYCODE_DPAD_LEFT`)
     * - [verticalSteps]:   `> 0` = down (`KEYCODE_DPAD_DOWN`),   `< 0` = up (`KEYCODE_DPAD_UP`)
     */
    data class StepDelta(
        val horizontalSteps: Int = 0,
        val verticalSteps: Int = 0
    ) {
        val hasMovement: Boolean get() = horizontalSteps != 0 || verticalSteps != 0
    }

    var isActive: Boolean = false
        private set

    var lastAxis: Axis = Axis.NONE
        private set

    private var anchorX: Float = 0f
    private var anchorY: Float = 0f
    private var accumX: Float = 0f
    private var accumY: Float = 0f

    /**
     * Checks whether an immediate drag from Spacebar (before long-press fires) should activate
     * 2D cursor mode, returning the initial 1-step [StepDelta] if triggered, or `null` otherwise.
     */
    fun checkImmediateActivation(dxPx: Float, dyPx: Float, density: Float): StepDelta? {
        val safeDensity = density.coerceAtLeast(0.5f)
        val horizThresholdPx = activationHorizontalDp * safeDensity
        val vertThresholdPx = activationVerticalDp * safeDensity

        val horizTriggered = abs(dxPx) >= horizThresholdPx
        val vertTriggered = abs(dyPx) >= vertThresholdPx
        if (!horizTriggered && !vertTriggered) return null

        // Pick whichever axis crossed its normalized threshold further
        val horizScore = abs(dxPx) / horizThresholdPx
        val vertScore = abs(dyPx) / vertThresholdPx
        return if (horizTriggered && (!vertTriggered || horizScore >= vertScore)) {
            StepDelta(horizontalSteps = if (dxPx > 0f) 1 else -1, verticalSteps = 0)
        } else {
            StepDelta(horizontalSteps = 0, verticalSteps = if (dyPx > 0f) 1 else -1)
        }
    }

    /**
     * Starts a 2D trackpad session anchored at ([xPx], [yPx]).
     */
    fun begin(xPx: Float, yPx: Float, initialAxis: Axis = Axis.NONE) {
        isActive = true
        anchorX = xPx
        anchorY = yPx
        accumX = 0f
        accumY = 0f
        lastAxis = initialAxis
    }

    /**
     * Processes a pointer movement to ([xPx], [yPx]) and returns any discrete horizontal/vertical
     * cursor steps to emit.
     */
    fun onMove(xPx: Float, yPx: Float, density: Float): StepDelta {
        if (!isActive) return StepDelta()

        val safeDensity = density.coerceAtLeast(0.5f)
        val stepXPx = horizontalStepDp * safeDensity
        val stepYPx = verticalStepDp * safeDensity

        val dx = xPx - anchorX
        val dy = yPx - anchorY
        anchorX = xPx
        anchorY = yPx

        val absDx = abs(dx)
        val absDy = abs(dy)

        val horizontallyDominant = absDx > 0f && absDx >= absDy * axisDominanceRatio
        val verticallyDominant = absDy > 0f && absDy >= absDx * axisDominanceRatio

        // Apply light cross-axis damping only when motion is clearly aligned with one axis.
        // Intentional diagonal drags accumulate both X and Y at 100% gain.
        val effectiveDx = if (verticallyDominant) dx * crossAxisDamping else dx
        val effectiveDy = if (horizontallyDominant) dy * crossAxisDamping else dy

        accumX += effectiveDx
        accumY += effectiveDy

        var hSteps = 0
        while (true) {
            val thresholdX = if (lastAxis == Axis.VERTICAL) {
                stepXPx * orthogonalHysteresisFactor
            } else {
                stepXPx
            }
            if (accumX >= thresholdX) {
                accumX -= thresholdX
                hSteps++
                lastAxis = Axis.HORIZONTAL
                if (horizontallyDominant) {
                    accumY *= crossAxisStepDecay
                }
            } else if (accumX <= -thresholdX) {
                accumX += thresholdX
                hSteps--
                lastAxis = Axis.HORIZONTAL
                if (horizontallyDominant) {
                    accumY *= crossAxisStepDecay
                }
            } else {
                break
            }
        }

        var vSteps = 0
        while (true) {
            val thresholdY = if (lastAxis == Axis.HORIZONTAL) {
                stepYPx * orthogonalHysteresisFactor
            } else {
                stepYPx
            }
            if (accumY >= thresholdY) {
                accumY -= thresholdY
                vSteps++
                lastAxis = Axis.VERTICAL
                if (verticallyDominant) {
                    accumX *= crossAxisStepDecay
                }
            } else if (accumY <= -thresholdY) {
                accumY += thresholdY
                vSteps--
                lastAxis = Axis.VERTICAL
                if (verticallyDominant) {
                    accumX *= crossAxisStepDecay
                }
            } else {
                break
            }
        }

        return StepDelta(horizontalSteps = hSteps, verticalSteps = vSteps)
    }

    /**
     * Ends the current trackpad session and clears all accumulators.
     */
    fun reset() {
        isActive = false
        anchorX = 0f
        anchorY = 0f
        accumX = 0f
        accumY = 0f
        lastAxis = Axis.NONE
    }

    companion object {
        /** Crisp horizontal character step (~11.5 dp per character). */
        const val HORIZONTAL_STEP_DP = 11.5f

        /** Deliberate vertical line step (~24 dp per line, coarser than horizontal). */
        const val VERTICAL_STEP_DP = 24.0f

        /** Immediate horizontal slide from spacebar to enter cursor mode before long-press. */
        const val ACTIVATION_HORIZONTAL_DP = 14.0f

        /** Deliberate vertical slide from spacebar to enter cursor mode before long-press. */
        const val ACTIVATION_VERTICAL_DP = 24.0f

        /** Ratio (primary / secondary) above which motion is treated as single-axis dominant (~24° cone). */
        const val AXIS_DOMINANCE_RATIO = 2.2f

        /** Attenuation applied to minor-axis delta during clearly single-axis movement. */
        const val CROSS_AXIS_DAMPING = 0.25f

        /** Decay applied to orthogonal accumulator when a dominant-axis step fires. */
        const val CROSS_AXIS_STEP_DECAY = 0.35f

        /** Slight extra threshold multiplier (15%) to switch onto the orthogonal axis after stepping. */
        const val ORTHOGONAL_HYSTERESIS_FACTOR = 1.15f
    }
}
