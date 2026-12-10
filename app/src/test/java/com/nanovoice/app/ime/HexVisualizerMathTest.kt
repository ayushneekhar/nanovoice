package com.nanovoice.app.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HexVisualizerMathTest {

    @Test
    fun `bell envelope is symmetrical with peak at center and smooth taper to edges`() {
        val count = 19
        val center = count / 2
        assertEquals(1f, HexVisualizerMath.bellEnvelope(center, count), 1e-5f)
        assertEquals(0.25f, HexVisualizerMath.bellEnvelope(0, count), 1e-5f)
        assertEquals(0.25f, HexVisualizerMath.bellEnvelope(count - 1, count), 1e-5f)

        for (i in 0 until center) {
            val left = HexVisualizerMath.bellEnvelope(i, count)
            val right = HexVisualizerMath.bellEnvelope(count - 1 - i, count)
            assertEquals("Envelope must be symmetrical at $i", left, right, 1e-5f)
            assertTrue(
                "Envelope must increase monotonically toward center",
                HexVisualizerMath.bellEnvelope(i + 1, count) > left
            )
        }
    }

    @Test
    fun `idle breathing stays subtle while active speech drives tall dynamic ripples`() {
        val count = 19
        val center = count / 2

        val idleCenter = HexVisualizerMath.computeBarTarget(center, count, energy = 0f, phase = 1.2f)
        assertTrue("Idle center bar should gently breathe (0.04..0.12), got $idleCenter", idleCenter in 0.04f..0.12f)

        // Across a full wave cycle at strong speech energy, center bar should reach near-full height
        var maxCenter = 0f
        var minCenter = 1f
        for (step in 0..60) {
            val phase = step * 0.2f
            val v = HexVisualizerMath.computeBarTarget(center, count, energy = 0.9f, phase = phase)
            assertTrue("Bar target must stay in [0, 1], got $v", v in 0f..1f)
            if (v > maxCenter) maxCenter = v
            if (v < minCenter) minCenter = v
        }
        assertTrue("Expected dynamic peak >= 0.85 during strong speech, got $maxCenter", maxCenter >= 0.85f)
        assertTrue("Expected visible ripple modulation during speech, spread=${maxCenter - minCenter}", (maxCenter - minCenter) >= 0.25f)
    }

    @Test
    fun `stepBarLevel uses fast rise and silky decay and is frame-rate independent`() {
        val dt60 = HexVisualizerMath.REF_DT_60FPS
        val dt120 = dt60 * 0.5f

        val rose = HexVisualizerMath.stepBarLevel(current = 0f, target = 1f, dtSeconds = dt60)
        val decayed = HexVisualizerMath.stepBarLevel(current = 1f, target = 0f, dtSeconds = dt60)
        assertEquals(HexVisualizerMath.RISE_ALPHA_60FPS, rose, 1e-5f)
        assertEquals(1f - HexVisualizerMath.DECAY_ALPHA_60FPS, decayed, 1e-5f)

        // Two 120fps steps should equal one 60fps step
        val step1 = HexVisualizerMath.stepBarLevel(current = 0f, target = 1f, dtSeconds = dt120)
        val step2 = HexVisualizerMath.stepBarLevel(current = step1, target = 1f, dtSeconds = dt120)
        assertEquals(rose, step2, 1e-4f)
    }

    @Test
    fun `modulatedMintColor increases opacity and luminance with bar height`() {
        val low = HexVisualizerMath.modulatedMintColor(0f)
        val high = HexVisualizerMath.modulatedMintColor(1f)

        val lowAlpha = (low ushr 24) and 0xFF
        val highAlpha = (high ushr 24) and 0xFF
        val lowGreen = (low ushr 8) and 0xFF
        val highGreen = (high ushr 8) and 0xFF

        assertEquals(95, lowAlpha)
        assertEquals(255, highAlpha)
        assertTrue("Peak bar should have subtle luminance lift", highGreen > lowGreen)
    }
}
