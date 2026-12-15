package com.nanovoice.app.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpacebarTrackpadControllerTest {

    private val density = 3.0f // Typical xxhdpi phone density (1 dp = 3 px)
    private fun dp(v: Float): Float = v * density

    @Test
    fun `immediate activation ignores tiny tap jitter`() {
        val controller = SpacebarTrackpadController()
        assertNull(controller.checkImmediateActivation(dp(6f), dp(8f), density))
        assertNull(controller.checkImmediateActivation(dp(-13.9f), dp(-23.9f), density))
    }

    @Test
    fun `immediate activation triggers on horizontal or deliberate vertical drag`() {
        val controller = SpacebarTrackpadController()

        val right = controller.checkImmediateActivation(dp(14.5f), dp(2f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(horizontalSteps = 1, verticalSteps = 0), right)

        val left = controller.checkImmediateActivation(dp(-15f), dp(-3f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(horizontalSteps = -1, verticalSteps = 0), left)

        val up = controller.checkImmediateActivation(dp(2f), dp(-24.5f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(horizontalSteps = 0, verticalSteps = -1), up)

        val down = controller.checkImmediateActivation(dp(-3f), dp(25f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(horizontalSteps = 0, verticalSteps = 1), down)
    }

    @Test
    fun `pure horizontal scrubbing steps crisply at 11_5dp cadence`() {
        val controller = SpacebarTrackpadController()
        controller.begin(xPx = dp(100f), yPx = dp(200f))

        // Below 11.5dp -> no step yet
        val d0 = controller.onMove(dp(110f), dp(200f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(0, 0), d0)

        // Crossing 11.5dp -> +1 right
        val d1 = controller.onMove(dp(112f), dp(200f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(horizontalSteps = 1, verticalSteps = 0), d1)
        assertEquals(SpacebarTrackpadController.Axis.HORIZONTAL, controller.lastAxis)

        // Rapid scrub +35dp -> +3 right
        val d2 = controller.onMove(dp(147f), dp(200f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(horizontalSteps = 3, verticalSteps = 0), d2)

        // Reverse left -24dp -> -2 left
        val d3 = controller.onMove(dp(123f), dp(200f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(horizontalSteps = -2, verticalSteps = 0), d3)
    }

    @Test
    fun `pure vertical drag steps smoothly across multiple lines including above keyboard bounds`() {
        val controller = SpacebarTrackpadController()
        controller.begin(xPx = dp(180f), yPx = dp(50f))

        // Below 24dp -> no vertical step yet
        val d0 = controller.onMove(dp(180f), dp(30f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(0, 0), d0)

        // Crossing -24dp upward -> -1 (DPAD_UP)
        val d1 = controller.onMove(dp(180f), dp(25f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(horizontalSteps = 0, verticalSteps = -1), d1)
        assertEquals(SpacebarTrackpadController.Axis.VERTICAL, controller.lastAxis)

        // Continue dragging far upward (into negative Y above the keyboard view!)
        val d2 = controller.onMove(dp(180f), dp(-48f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(horizontalSteps = 0, verticalSteps = -3), d2)

        // Drag back down +50dp -> +2 (DPAD_DOWN)
        val d3 = controller.onMove(dp(180f), dp(2f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(horizontalSteps = 0, verticalSteps = 2), d3)
    }

    @Test
    fun `fast horizontal scrubbing with slight vertical wobble does not accidentally jump lines`() {
        val controller = SpacebarTrackpadController()
        var x = dp(50f)
        var y = dp(200f)
        controller.begin(x, y)

        var totalH = 0
        var totalV = 0
        // 12 frames: +15dp horizontal and +2.5dp vertical wobble per frame
        // Total travel: +180dp horizontal, +30dp vertical drift (would exceed 24dp without anti-wobble)
        repeat(12) {
            x += dp(15f)
            y += dp(2.5f)
            val delta = controller.onMove(x, y, density)
            totalH += delta.horizontalSteps
            totalV += delta.verticalSteps
        }

        assertTrue("Expected ~15 horizontal steps, got $totalH", totalH in 14..16)
        assertEquals("Slight vertical wobble during horizontal scrub must not jump lines", 0, totalV)
    }

    @Test
    fun `vertical line scrolling with slight horizontal wobble does not accidentally shift sideways`() {
        val controller = SpacebarTrackpadController()
        var x = dp(180f)
        var y = dp(220f)
        controller.begin(x, y)

        var totalH = 0
        var totalV = 0
        // 8 frames: -15dp vertical and +2.2dp horizontal wobble per frame
        // Total travel: -120dp vertical (5 lines), +17.6dp horizontal drift (would exceed 11.5dp without anti-wobble)
        repeat(8) {
            x += dp(2.2f)
            y -= dp(15f)
            val delta = controller.onMove(x, y, density)
            totalH += delta.horizontalSteps
            totalV += delta.verticalSteps
        }

        assertEquals("Expected 5 upward line steps", -5, totalV)
        assertEquals("Slight horizontal wobble during vertical scroll must not drift sideways", 0, totalH)
    }

    @Test
    fun `deliberate 90 degree turn from horizontal to vertical switches axes smoothly`() {
        val controller = SpacebarTrackpadController()
        var x = dp(100f)
        var y = dp(200f)
        controller.begin(x, y)

        // Scrub right first
        x += dp(24f)
        val first = controller.onMove(x, y, density)
        assertEquals(2, first.horizontalSteps)
        assertEquals(0, first.verticalSteps)
        assertEquals(SpacebarTrackpadController.Axis.HORIZONTAL, controller.lastAxis)

        // Turn 90 degrees straight up: first vertical step uses 1.15x hysteresis (27.6dp)
        y -= dp(25f)
        val beforeHysteresis = controller.onMove(x, y, density)
        assertEquals(0, beforeHysteresis.verticalSteps)

        // Pushing past 27.6dp triggers first UP step and locks lastAxis to VERTICAL
        y -= dp(4f) // total -29dp
        val switched = controller.onMove(x, y, density)
        assertEquals(-1, switched.verticalSteps)
        assertEquals(0, switched.horizontalSteps)
        assertEquals(SpacebarTrackpadController.Axis.VERTICAL, controller.lastAxis)

        // Subsequent vertical lines use normal 24dp cadence
        y -= dp(24f)
        val nextLine = controller.onMove(x, y, density)
        assertEquals(-1, nextLine.verticalSteps)
    }

    @Test
    fun `intentional 45 degree diagonal drag moves both axes smoothly`() {
        val controller = SpacebarTrackpadController()
        var x = dp(100f)
        var y = dp(200f)
        controller.begin(x, y)

        var totalH = 0
        var totalV = 0
        // 6 frames of (+12dp, -12dp) -> total +72dp right, -72dp up
        repeat(6) {
            x += dp(12f)
            y -= dp(12f)
            val delta = controller.onMove(x, y, density)
            totalH += delta.horizontalSteps
            totalV += delta.verticalSteps
        }

        assertTrue("Expected >= 5 right steps on diagonal drag, got $totalH", totalH >= 5)
        assertTrue("Expected <= -2 up steps on diagonal drag, got $totalV", totalV <= -2)
    }

    @Test
    fun `inactive or reset controller emits no steps and clears stale accumulators`() {
        val controller = SpacebarTrackpadController()
        assertFalse(controller.isActive)
        assertEquals(SpacebarTrackpadController.StepDelta(0, 0), controller.onMove(dp(50f), dp(50f), density))

        controller.begin(dp(100f), dp(100f))
        assertTrue(controller.isActive)
        // Accumulate partial progress just under thresholds
        controller.onMove(dp(110f), dp(80f), density)

        controller.reset()
        assertFalse(controller.isActive)
        assertEquals(SpacebarTrackpadController.Axis.NONE, controller.lastAxis)

        // New session starts completely fresh
        controller.begin(dp(100f), dp(100f))
        val d = controller.onMove(dp(105f), dp(95f), density)
        assertEquals(SpacebarTrackpadController.StepDelta(0, 0), d)
    }
}
