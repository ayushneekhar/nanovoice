package com.nanovoice.app.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun `silence produces strictly zero waveY and a flat calm center line with near-zero non-center rows`() {
        val rows = HexVisualizerMath.DOT_ROWS
        val centerRow = rows / 2 // row 3

        // Across arbitrary columns and phases, silence must NEVER deflect waveY from 0f
        for (phase in listOf(0f, 0.7f, 2.3f, 5.1f)) {
            for (c in 0..48) {
                val xNorm = c / 48f
                val waveY = HexVisualizerMath.computeWaveY(
                    xNorm = xNorm,
                    columnEnergy = 0f,
                    phase = phase
                )
                assertEquals("waveY must be strictly 0f during silence at x=$xNorm, phase=$phase", 0f, waveY, 1e-6f)
            }
        }

        // Dot intensities at center column during silence: soft center row, near-zero elsewhere
        for (r in 0 until rows) {
            val intensity = HexVisualizerMath.computeWaveDotIntensity(
                row = r,
                rows = rows,
                waveY = 0f,
                columnEnergy = 0f,
                xNorm = 0.5f
            )
            if (r == centerRow) {
                assertEquals(
                    "Center row should show calm idle presence during silence",
                    HexVisualizerMath.IDLE_CENTER_INTENSITY,
                    intensity,
                    1e-5f
                )
            } else {
                assertTrue(
                    "Non-center row $r must stay near-zero during silence, got $intensity",
                    intensity < 0.01f
                )
            }
        }

        // Pill edges still fade cleanly to 0 even on the center row
        assertEquals(
            0f,
            HexVisualizerMath.computeWaveDotIntensity(centerRow, rows, waveY = 0f, columnEnergy = 0f, xNorm = 0f),
            1e-6f
        )
    }

    @Test
    fun `speech produces a true signed S-curve with single-peak Gaussian per column, not filled bars`() {
        val cols = 50
        val rows = HexVisualizerMath.DOT_ROWS

        // 1. Across columns with active speech, waveY must swing both positive and negative (S-shape)
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (c in 0 until cols) {
            val xNorm = c / (cols - 1).toFloat()
            val y = HexVisualizerMath.computeWaveY(xNorm = xNorm, columnEnergy = 0.9f, phase = 0.5f)
            assertTrue("waveY must stay within [-1, 1], got $y", y in -1f..1f)
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        assertTrue("S-curve must reach negative crest (< -0.55), got $minY", minY < -0.55f)
        assertTrue("S-curve must reach positive trough (> +0.55), got $maxY", maxY > 0.55f)

        // Edges taper cleanly to 0 even during loud speech
        assertEquals(0f, HexVisualizerMath.computeWaveY(0f, columnEnergy = 1f, phase = 1.2f), 1e-6f)
        assertEquals(0f, HexVisualizerMath.computeWaveY(1f, columnEnergy = 1f, phase = 1.2f), 1e-6f)

        // 2. Single-peak Gaussian per column (NOT a symmetric vertical bar):
        // When waveY = +0.80 (near bottom row 5.4), bottom rows 5..6 glow brightly while
        // center row 3 and top rows 0..2 remain dark!
        val bottomPeak = (0 until rows).map { r ->
            HexVisualizerMath.computeWaveDotIntensity(
                row = r,
                rows = rows,
                waveY = 0.80f,
                columnEnergy = 0.9f,
                xNorm = 0.5f
            )
        }
        assertTrue("Row 5 near positive waveY should be bright (> 0.70), got ${bottomPeak[5]}", bottomPeak[5] > 0.70f)
        assertTrue("Row 6 near positive waveY should be bright (> 0.50), got ${bottomPeak[6]}", bottomPeak[6] > 0.50f)
        assertTrue("Center row 3 must be dim (< 0.05) when curve is at bottom (no bar fill), got ${bottomPeak[3]}", bottomPeak[3] < 0.05f)
        assertTrue("Opposite top row 1 must be off (< 0.005) (no symmetric bar), got ${bottomPeak[1]}", bottomPeak[1] < 0.005f)
        assertTrue("Opposite top row 0 must be off (< 0.001), got ${bottomPeak[0]}", bottomPeak[0] < 0.001f)

        // Symmetric check for negative crest (waveY = -0.80 -> near top row 0.6)
        val topPeak = (0 until rows).map { r ->
            HexVisualizerMath.computeWaveDotIntensity(
                row = r,
                rows = rows,
                waveY = -0.80f,
                columnEnergy = 0.9f,
                xNorm = 0.5f
            )
        }
        assertTrue("Row 1 near negative waveY should be bright (> 0.70), got ${topPeak[1]}", topPeak[1] > 0.70f)
        assertTrue("Row 0 near negative waveY should be bright (> 0.50), got ${topPeak[0]}", topPeak[0] > 0.50f)
        assertTrue("Center row 3 must be dim (< 0.05) when curve is at top (no bar fill), got ${topPeak[3]}", topPeak[3] < 0.05f)
        assertTrue("Opposite bottom row 5 must be off (< 0.005), got ${topPeak[5]}", topPeak[5] < 0.005f)
    }

    @Test
    fun `center-outward history blooms immediately at center, propagates syllable S-wave packets, and flattens on silence`() {
        val cols = 49 // odd so exact center is col 24
        val center = cols / 2
        val history = FloatArray(HexVisualizerMath.HISTORY_CAPACITY)
        val out = FloatArray(cols)

        // 1. Complete silence -> every column energy and waveY is strictly 0f
        HexVisualizerMath.computeCenterOutwardColumns(cols, history, history.size, liveEnergy = 0f, subStepFrac = 0f, outColumns = out)
        for (c in 0 until cols) {
            assertEquals("Silent column $c must be 0f", 0f, out[c], 1e-6f)
            assertEquals(0f, HexVisualizerMath.computeWaveY(c / (cols - 1).toFloat(), out[c], phase = 1.0f), 1e-6f)
        }

        // 2. Syllable onset (liveEnergy = 0.9f) -> center blooms immediately while outer columns stay silent
        HexVisualizerMath.computeCenterOutwardColumns(cols, history, history.size, liveEnergy = 0.9f, subStepFrac = 0f, outColumns = out)
        assertEquals(0.9f, out[center], 1e-5f)
        assertEquals(0f, out[center - 2], 1e-5f)
        assertEquals(0f, out[center + 2], 1e-5f)

        // 3. Pulse propagates outward symmetrically as history shifts and silence follows
        history[4] = 0.85f // pulse is now 5 slots old (age = 5)
        HexVisualizerMath.computeCenterOutwardColumns(cols, history, history.size, liveEnergy = 0f, subStepFrac = 0f, outColumns = out)
        assertEquals("Center returns to flat 0f during pause", 0f, out[center], 1e-5f)
        assertEquals("Left radiating pulse at -5", 0.85f, out[center - 5], 1e-5f)
        assertEquals("Right radiating pulse at +5", 0.85f, out[center + 5], 1e-5f)

        // Center waveY flattens strictly to 0f while the propagating packet carries non-zero S-wave displacement
        assertEquals(0f, HexVisualizerMath.computeWaveY(center / (cols - 1).toFloat(), out[center], phase = 0.4f), 1e-6f)

        // 4. Full left-right symmetry of amplitude envelope across all columns for arbitrary history
        history[0] = 0.3f
        history[1] = 0.7f
        history[2] = 0.5f
        HexVisualizerMath.computeCenterOutwardColumns(cols, history, history.size, liveEnergy = 0.2f, subStepFrac = 0.4f, outColumns = out)
        for (c in 0 until cols) {
            assertEquals("Column $c must mirror column ${cols - 1 - c}", out[c], out[cols - 1 - c], 1e-5f)
        }
    }

    @Test
    fun `phaseSpeed advances gently in silence and accelerates smoothly during speech`() {
        val silentSpeed = HexVisualizerMath.phaseSpeed(0f)
        val speechSpeed = HexVisualizerMath.phaseSpeed(1f)
        assertEquals(HexVisualizerMath.IDLE_PHASE_SPEED, silentSpeed, 1e-5f)
        assertTrue("Speech phase speed ($speechSpeed) must be much faster than idle ($silentSpeed)", speechSpeed > silentSpeed * 5f)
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
    fun `stepLevel uses snappy rise, clean decay, zero snap, and is frame-rate independent`() {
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

        // Tiny residual decays snap cleanly to exact 0f
        val snapped = HexVisualizerMath.stepLevel(current = 0.005f, target = 0f, dtSeconds = dt60)
        assertEquals(0f, snapped, 1e-6f)
    }
}
