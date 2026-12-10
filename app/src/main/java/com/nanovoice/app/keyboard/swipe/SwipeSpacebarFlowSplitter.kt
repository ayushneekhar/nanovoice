package com.nanovoice.app.keyboard.swipe

/**
 * Pure-Kotlin state machine for SwiftKey Flow-style continuous multi-word swiping through the Spacebar.
 *
 * Behavior:
 * - Collects normalized [SwipePoint]s for the active word while the finger is over letter keys.
 * - Ignores shallow top-edge grazes of the spacebar (e.g., when swiping bottom-row letters like
 *   `c/v/b/n/m`) by requiring the finger to dip at least [deepEntryFraction] into the spacebar
 *   height while horizontally inside the spacebar bounds.
 * - If the finger only grazed the top edge of spacebar and returns to letter keys, the buffered
 *   transition points are merged seamlessly back into the current word without splitting.
 * - If the finger deliberately dips into the spacebar and then glides back up above the spacebar
 *   exit margin onto letter keys, emits [Action.WordBoundary] containing the clean pre-spacebar
 *   word path (without the downward dip points) and immediately starts collecting the next word.
 * - On finger-up ([finish]), returns the remaining clean word path (stripping any trailing
 *   deliberate spacebar dip if the user lifted off on the spacebar).
 */
class SwipeSpacebarFlowSplitter(
    private val deepEntryFraction: Float = DEFAULT_DEEP_ENTRY_FRACTION,
    private val exitMarginFraction: Float = DEFAULT_EXIT_MARGIN_FRACTION,
    private val minWordPoints: Int = DEFAULT_MIN_WORD_POINTS
) {
    data class SpacebarBounds(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val height: Float get() = (bottom - top).coerceAtLeast(1f)
        fun containsX(x: Float): Boolean = x in left..right
    }

    sealed class Action {
        data object Continue : Action()
        data class WordBoundary(val completedWordPath: List<SwipePoint>) : Action()
    }

    private val currentWordPoints = ArrayList<SwipePoint>(128)
    private val spaceTransitionPoints = ArrayList<SwipePoint>(24)
    private var inSpaceZone = false
    private var deepSpaceEntered = false

    val currentPointCount: Int get() = currentWordPoints.size

    fun reset() {
        currentWordPoints.clear()
        spaceTransitionPoints.clear()
        inSpaceZone = false
        deepSpaceEntered = false
    }

    /**
     * Processes one pixel sample ([px], [py]) along with its normalized [normPoint] and
     * current [spacebar] bounds (or null if unavailable, e.g., on non-QWERTY pages).
     */
    fun onSample(
        px: Float,
        py: Float,
        normPoint: SwipePoint,
        spacebar: SpacebarBounds?
    ): Action {
        if (spacebar == null) {
            currentWordPoints.add(normPoint)
            return Action.Continue
        }

        val deepThresholdY = spacebar.top + spacebar.height * deepEntryFraction
        val exitThresholdY = spacebar.top - spacebar.height * exitMarginFraction

        if (py >= spacebar.top) {
            if (spacebar.containsX(px)) {
                if (!inSpaceZone) {
                    if (currentWordPoints.size >= minWordPoints) {
                        inSpaceZone = true
                        deepSpaceEntered = py >= deepThresholdY
                        spaceTransitionPoints.clear()
                        spaceTransitionPoints.add(normPoint)
                    } else {
                        currentWordPoints.add(normPoint)
                    }
                } else {
                    spaceTransitionPoints.add(normPoint)
                    if (py >= deepThresholdY) {
                        deepSpaceEntered = true
                    }
                }
            } else {
                // Below spacebar top but horizontally outside spacebar (e.g. comma/period/enter)
                if (inSpaceZone) {
                    spaceTransitionPoints.add(normPoint)
                } else {
                    currentWordPoints.add(normPoint)
                }
            }
            return Action.Continue
        }

        // Finger is above spacebar.top
        if (!inSpaceZone) {
            currentWordPoints.add(normPoint)
            return Action.Continue
        }

        // Returning from spacebar zone back up toward letter rows
        if (deepSpaceEntered) {
            if (py <= exitThresholdY) {
                val completed = if (currentWordPoints.size >= minWordPoints) {
                    currentWordPoints.toList()
                } else {
                    emptyList()
                }
                currentWordPoints.clear()
                spaceTransitionPoints.clear()
                inSpaceZone = false
                deepSpaceEntered = false
                currentWordPoints.add(normPoint)
                return if (completed.size >= minWordPoints) {
                    Action.WordBoundary(completed)
                } else {
                    Action.Continue
                }
            } else {
                // Still in the narrow gap between spacebar.top and exitThresholdY; wait to confirm exit
                spaceTransitionPoints.add(normPoint)
                return Action.Continue
            }
        } else {
            // Shallow graze only — merge transition points back so no letter stroke data is lost
            currentWordPoints.addAll(spaceTransitionPoints)
            spaceTransitionPoints.clear()
            inSpaceZone = false
            currentWordPoints.add(normPoint)
            return Action.Continue
        }
    }

    /**
     * Finalizes the gesture on pointer-up and returns the final word's normalized path
     * (or an empty list if fewer than [minWordPoints] were recorded).
     */
    fun finish(
        upX: Float,
        upY: Float,
        upNormPoint: SwipePoint?,
        spacebar: SpacebarBounds?
    ): List<SwipePoint> {
        val result = if (inSpaceZone && deepSpaceEntered) {
            // User lifted finger while still on spacebar after a deliberate dip:
            // emit the clean pre-spacebar word path without the downward spacebar tail.
            if (currentWordPoints.size >= minWordPoints) currentWordPoints.toList() else emptyList()
        } else {
            if (spaceTransitionPoints.isNotEmpty()) {
                currentWordPoints.addAll(spaceTransitionPoints)
            }
            if (upNormPoint != null) {
                val isDeepInSpaceOnUp = spacebar != null &&
                    spacebar.containsX(upX) &&
                    upY >= spacebar.top + spacebar.height * deepEntryFraction
                if (!isDeepInSpaceOnUp) {
                    currentWordPoints.add(upNormPoint)
                }
            }
            if (currentWordPoints.size >= minWordPoints) currentWordPoints.toList() else emptyList()
        }
        reset()
        return result
    }

    companion object {
        const val DEFAULT_DEEP_ENTRY_FRACTION = 0.30f
        const val DEFAULT_EXIT_MARGIN_FRACTION = 0.14f
        const val DEFAULT_MIN_WORD_POINTS = 2
    }
}
