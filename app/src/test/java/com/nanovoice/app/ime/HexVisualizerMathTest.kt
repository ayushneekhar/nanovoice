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
    fun `silence settles cleanly to a flat calm center line with zero non-center deflection`() {
        val rows = HexVisualizerMath.DOT_ROWS
        val centerRow = rows / 2 // row 3

        for (r in 0 until rows) {
            val intensity = HexVisualizerMath.computeColumnDotIntensity(
                row = r,
                rows = rows,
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
                assertEquals(
                    "Non-center row $r MUST be strictly 0f during silence (no fake bouncing)",
                    0f,
                    intensity,
                    1e-6f
                )
            }
        }

        // Pill edges still fade cleanly to 0 even on the center row
        assertEquals(
            0f,
            HexVisualizerMath.computeColumnDotIntensity(centerRow, rows, columnEnergy = 0f, xNorm = 0f),
            1e-6f
        )
    }

    @Test
    fun `speech energy drives crisp symmetrical vertical bar growth across all 7 rows`() {
        val rows = HexVisualizerMath.DOT_ROWS

        // Soft speech (0.35 -> halfHeight = 1.05): rows 2, 3, 4 lit; outer rows 0, 1, 5, 6 off
        assertEquals(1f, HexVisualizerMath.computeColumnDotIntensity(3, rows, 0.35f, 0.5f), 1e-4f)
        assertEquals(1f, HexVisualizerMath.computeColumnDotIntensity(2, rows, 0.35f, 0.5f), 1e-4f)
        assertEquals(1f, HexVisualizerMath.computeColumnDotIntensity(4, rows, 0.35f, 0.5f), 1e-4f)
        assertEquals(0f, HexVisualizerMath.computeColumnDotIntensity(1, rows, 0.35f, 0.5f), 1e-5f)
        assertEquals(0f, HexVisualizerMath.computeColumnDotIntensity(0, rows, 0.35f, 0.5f), 1e-5f)

        // Normal speech (0.67 -> halfHeight = 2.01): rows 1..5 lit symmetrically; outer rows 0, 6 off
        for (r in 1..5) {
            assertEquals(1f, HexVisualizerMath.computeColumnDotIntensity(r, rows, 0.67f, 0.5f), 1e-4f)
        }
        assertEquals(0f, HexVisualizerMath.computeColumnDotIntensity(0, rows, 0.67f, 0.5f), 1e-5f)
        assertEquals(0f, HexVisualizerMath.computeColumnDotIntensity(6, rows, 0.67f, 0.5f), 1e-5f)

        // Loud speech (1.0 -> halfHeight = 3.0): all 7 rows pure white!
        for (r in 0 until rows) {
            assertEquals(1f, HexVisualizerMath.computeColumnDotIntensity(r, rows, 1.0f, 0.5f), 1e-4f)
        }

        // Smooth tip falloff (0.50 -> halfHeight = 1.50): rows 1 and 5 glow softly and equally
        val topTip = HexVisualizerMath.computeColumnDotIntensity(1, rows, 0.50f, 0.5f)
        val botTip = HexVisualizerMath.computeColumnDotIntensity(5, rows, 0.50f, 0.5f)
        assertEquals("Top and bottom tips must be symmetrical", topTip, botTip, 1e-5f)
        assertTrue("Anti-aliased tip should glow softly in (0.10..0.60), got $topTip", topTip in 0.10f..0.60f)
    }

    @Test
    fun `center-outward history blooms immediately at center, radiates symmetrically, and clears on silence`() {
        val cols = 49 // odd so exact center is col 24
        val center = cols / 2
        val history = FloatArray(HexVisualizerMath.HISTORY_CAPACITY)
        val out = FloatArray(cols)

        // 1. Complete silence -> every column is strictly 0f
        HexVisualizerMath.computeCenterOutwardColumns(cols, history, history.size, liveEnergy = 0f, subStepFrac = 0f, outColumns = out)
        for (c in 0 until cols) {
            assertEquals("Silent column $c must be 0f", 0f, out[c], 1e-6f)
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

        // 4. Full left-right symmetry across all columns for arbitrary history
        history[0] = 0.3f
        history[1] = 0.7f
        history[2] = 0.5f
        HexVisualizerMath.computeCenterOutwardColumns(cols, history, history.size, liveEnergy = 0.2f, subStepFrac = 0.4f, outColumns = out)
        for (c in 0 until cols) {
            assertEquals("Column $c must mirror column ${cols - 1 - c}", out[c], out[cols - 1 - c], 1e-5f)
        }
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
