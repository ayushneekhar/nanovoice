package com.nanovoice.app.keyboard.swipe

import kotlin.math.hypot
import kotlin.math.max

/**
 * Pure-Kotlin gate deciding when a finger drag on a QWERTY letter key becomes a deliberate
 * swipe-to-type gesture rather than normal fast tap-typing finger drift / edge rollover.
 *
 * Previously, NanoVoice entered swipe mode on ANY adjacent key crossing (even 1–2 dp across a
 * shared key edge) or at 15 dp travel inside the same key. Requiring BOTH substantial travel
 * distance (~1 full key width / >= 34 dp), clear departure beyond the starting key's border
 * (>= 10 dp outside its rect), and a brief dwell/fast-zip check prevents accidental swipes
 * during rapid tap-typing while keeping intentional 2+ letter swipes effortless.
 */
object SwipeActivationPolicy {

    const val MIN_TRAVEL_DP = 34f
    const val MIN_TRAVEL_KEY_WIDTH_FRACTION = 0.95f
    const val MIN_OUTSIDE_START_KEY_DP = 10f
    const val FAST_TAP_GUARD_MS = 45L
    const val FAST_SWIPE_BYPASS_DP = 52f
    const val FAST_SWIPE_BYPASS_KEY_WIDTH_FRACTION = 1.40f
    const val MIN_COMMIT_PATH_DP = 36f
    const val MIN_COMMIT_KEY_WIDTH_FRACTION = 1.0f

    fun minActivationDistancePx(density: Float, startKeyWidthPx: Float): Float =
        max(MIN_TRAVEL_DP * density, startKeyWidthPx * MIN_TRAVEL_KEY_WIDTH_FRACTION)

    fun fastBypassDistancePx(density: Float, startKeyWidthPx: Float): Float =
        max(FAST_SWIPE_BYPASS_DP * density, startKeyWidthPx * FAST_SWIPE_BYPASS_KEY_WIDTH_FRACTION)

    fun minCommitPathLengthPx(density: Float, startKeyWidthPx: Float): Float =
        max(MIN_COMMIT_PATH_DP * density, startKeyWidthPx * MIN_COMMIT_KEY_WIDTH_FRACTION)

    fun distanceOutsideRect(
        x: Float,
        y: Float,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ): Float {
        val clampedX = x.coerceIn(left, right)
        val clampedY = y.coerceIn(top, bottom)
        return hypot((x - clampedX).toDouble(), (y - clampedY).toDouble()).toFloat()
    }

    /**
     * Returns `true` ONLY when the pointer movement represents a deliberate swipe gesture.
     */
    fun shouldActivateSwipe(
        downX: Float,
        downY: Float,
        currentX: Float,
        currentY: Float,
        startKeyLeft: Float,
        startKeyTop: Float,
        startKeyRight: Float,
        startKeyBottom: Float,
        isDifferentKey: Boolean,
        elapsedMs: Long,
        density: Float
    ): Boolean {
        if (!isDifferentKey) return false

        val startKeyWidth = (startKeyRight - startKeyLeft).coerceAtLeast(1f)
        val travelPx = hypot((currentX - downX).toDouble(), (currentY - downY).toDouble()).toFloat()
        val minTravelPx = minActivationDistancePx(density, startKeyWidth)
        if (travelPx < minTravelPx) return false

        val outsidePx = distanceOutsideRect(
            x = currentX,
            y = currentY,
            left = startKeyLeft,
            top = startKeyTop,
            right = startKeyRight,
            bottom = startKeyBottom
        )
        if (outsidePx < MIN_OUTSIDE_START_KEY_DP * density) return false

        if (elapsedMs < FAST_TAP_GUARD_MS) {
            val fastBypassPx = fastBypassDistancePx(density, startKeyWidth)
            if (travelPx < fastBypassPx) return false
        }

        return true
    }

    fun hasMinimumCommitTravel(
        totalPathLengthPx: Float,
        startKeyWidthPx: Float,
        density: Float
    ): Boolean = totalPathLengthPx >= minCommitPathLengthPx(density, startKeyWidthPx)
}
