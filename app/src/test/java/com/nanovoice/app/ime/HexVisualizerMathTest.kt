package com.nanovoice.app.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class HexVisualizerMathTest {

    @Test
    fun `computeColumnCount scales evenly into ~46 to 56 columns on standard phone pill widths`() {
        val colsPhone = HexVisualizerMath.computeColumnCount(
            usableWidthPx = 240f,
            usableHeightPx = 26f,
            rows = HexVisualizerMath.DOT_ROWS
        )
        assertTrue("Expected ~46..56 columns on standard phone pill, got $colsPhone", colsPhone in 46..56)

        val colsNarrow = HexVisualizerMath.computeColumnCount(usableWidthPx = 40f, usableHeightPx = 26f)
        assertEquals(HexVisualizerMath.MIN_DOT_COLS, colsNarrow)

        val colsWide = HexVisualizerMath.computeColumnCount(usableWidthPx = 800f, usableHeightPx = 26f)
        assertEquals(HexVisualizerMath.MAX_DOT_COLS, colsWide)
    }

    @Test
    fun `edgeFade is symmetrical, zero at pill boundaries, and unity across interior`() {
        assertEquals(0f, HexVisualizerMath.edgeFade(0f), 1e-5f)
        assertEquals(0f, HexVisualizerMath.edgeFade(1f), 1e-5f)
        assertEquals(1f, HexVisualizerMath.edgeFade(0.5f), 1e-5f)
        assertEquals(1f, HexVisualizerMath.edgeFade(0.20f), 1e-5f)
        assertEquals(1f, HexVisualizerMath.edgeFade(0.80f), 1e-5f)

        var prev = -1f
        for (step in 0..14) {
            val x = step * 0.01f
            val left = HexVisualizerMath.edgeFade(x)
            val right = HexVisualizerMath.edgeFade(1f - x)
            assertEquals("edgeFade must be symmetrical at x=$x", left, right, 1e-5f)
            assertTrue("edgeFade must increase monotonically near left edge", left >= prev)
            prev = left
        }
    }

    @Test
    fun `silent pauses show gentle center ripple while speech drives wave across nearly all 7 rows`() {
        var maxIdleAbs = 0f
        for (step in 0..40) {
            val y = HexVisualizerMath.computeWaveY(xNorm = 0.5f, energy = 0f, phase = step * 0.25f)
            assertTrue("Idle waveY must stay in [-1, 1], got $y", y in -1f..1f)
            if (abs(y) > maxIdleAbs) maxIdleAbs = abs(y)
        }
        assertTrue("Expected gentle visible idle ripple (0.08..0.18), got $maxIdleAbs", maxIdleAbs in 0.08f..0.18f)

        var maxSpeechPos = 0f
        var minSpeechNeg = 0f
        for (step in 0..80) {
            val y = HexVisualizerMath.computeWaveY(xNorm = 0.5f, energy = 0.85f, phase = step * 0.2f)
            assertTrue("Speech waveY must stay in [-1, 1], got $y", y in -1f..1f)
            if (y > maxSpeechPos) maxSpeechPos = y
            if (y < minSpeechNeg) minSpeechNeg = y
        }
        assertTrue("Expected speech wave positive peak >= 0.85, got $maxSpeechPos", maxSpeechPos >= 0.85f)
        assertTrue("Expected speech wave negative trough <= -0.85, got $minSpeechNeg", minSpeechNeg <= -0.85f)
    }

    @Test
    fun `computeDotIntensity glides smoothly between rows via Gaussian vertical falloff`() {
        val rows = HexVisualizerMath.DOT_ROWS
        // Wave centered exactly on row 3 (waveY = 0f)
        val centerRow = HexVisualizerMath.computeDotIntensity(row = 3, rows = rows, waveY = 0f, xNorm = 0.5f, energy = 1f)
        val adjacentRow = HexVisualizerMath.computeDotIntensity(row = 2, rows = rows, waveY = 0f, xNorm = 0.5f, energy = 1f)
        val farRow = HexVisualizerMath.computeDotIntensity(row = 0, rows = rows, waveY = 0f, xNorm = 0.5f, energy = 1f)

        assertEquals(1f, centerRow, 1e-4f)
        assertTrue("Adjacent row should glow softly (< center, > far)", adjacentRow in 0.25f..0.70f)
        assertTrue("Far row should fall off close to 0, got $farRow", farRow < 0.05f)

        // Halfway between row 3 and row 4 (yRow = 3.5 -> waveY = 0.5 / 3.0) illuminates both equally!
        val midWaveY = 0.5f / 3f
        val row3 = HexVisualizerMath.computeDotIntensity(row = 3, rows = rows, waveY = midWaveY, xNorm = 0.5f, energy = 0.8f)
        val row4 = HexVisualizerMath.computeDotIntensity(row = 4, rows = rows, waveY = midWaveY, xNorm = 0.5f, energy = 0.8f)
        assertEquals("Adjacent rows straddling wave must glow equally", row3, row4, 1e-4f)
        assertTrue("Midway rows should have smooth high glow (> 0.65), got $row3", row3 > 0.65f)

        // Pill edges fade to zero
        assertEquals(
            0f,
            HexVisualizerMath.computeDotIntensity(row = 3, rows = rows, waveY = 0f, xNorm = 0f, energy = 1f),
            1e-5f
        )
    }

    @Test
    fun `finalizing shimmer travels horizontally across the matrix and fades at edges`() {
        val cols = 50
        val rows = HexVisualizerMath.DOT_ROWS
        val centerRow = rows / 2

        fun peakColumnAt(phase: Float): Int {
            var bestCol = 0
            var bestVal = -1f
            for (c in 0 until cols) {
                val v = HexVisualizerMath.computeFinalizingDotIntensity(c, cols, centerRow, rows, phase)
                assertTrue("Finalizing intensity must be in [0, 1], got $v", v in 0f..1f)
                if (v > bestVal) {
                    bestVal = v
                    bestCol = c
                }
            }
            return bestCol
        }

        val peakEarly = peakColumnAt(phase = 1.4f)
        val peakLater = peakColumnAt(phase = 2.6f)
        assertTrue("Finalizing pulse should travel rightward ($peakEarly -> $peakLater)", peakLater > peakEarly + 8)
        assertEquals(0f, HexVisualizerMath.computeFinalizingDotIntensity(0, cols, centerRow, rows, phase = 2.0f), 1e-5f)
        assertEquals(0f, HexVisualizerMath.computeFinalizingDotIntensity(cols - 1, cols, centerRow, rows, phase = 2.0f), 1e-5f)
    }

    @Test
    fun `blendDotColor smoothly transitions from dim gray inactive dot to crisp pure white`() {
        assertEquals(HexVisualizerMath.INACTIVE_DOT_COLOR, HexVisualizerMath.blendDotColor(0f))
        assertEquals(HexVisualizerMath.ACTIVE_DOT_COLOR, HexVisualizerMath.blendDotColor(1f))

        val mid = HexVisualizerMath.blendDotColor(0.5f)
        val midAlpha = (mid ushr 24) and 0xFF
        val midRed = (mid ushr 16) and 0xFF
        assertTrue("Mid-intensity alpha should lie strictly between inactive and 255, got $midAlpha", midAlpha in 140..220)
        assertTrue("Mid-intensity luminance should lie strictly between 0x38 and 255, got $midRed", midRed in 120..210)
    }

    @Test
    fun `stepLevel uses fast rise and silky decay and is frame-rate independent`() {
        val dt60 = HexVisualizerMath.REF_DT_60FPS
        val dt120 = dt60 * 0.5f

        val rose = HexVisualizerMath.stepLevel(current = 0f, target = 1f, dtSeconds = dt60)
        val decayed = HexVisualizerMath.stepLevel(current = 1f, target = 0f, dtSeconds = dt60)
        assertEquals(HexVisualizerMath.RISE_ALPHA_60FPS, rose, 1e-5f)
        assertEquals(1f - HexVisualizerMath.DECAY_ALPHA_60FPS, decayed, 1e-5f)

        // Two 120fps steps should match one 60fps step
        val step1 = HexVisualizerMath.stepLevel(current = 0f, target = 1f, dtSeconds = dt120)
        val step2 = HexVisualizerMath.stepLevel(current = step1, target = 1f, dtSeconds = dt120)
        assertEquals(rose, step2, 1e-4f)
    }
}
