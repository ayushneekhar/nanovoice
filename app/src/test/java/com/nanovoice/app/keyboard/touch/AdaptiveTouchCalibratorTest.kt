package com.nanovoice.app.keyboard.touch

import com.nanovoice.app.keyboard.swipe.QwertyGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AdaptiveTouchCalibratorTest {

    /** Pixel grid matching the real 1440 px wide layout: 125.6 px keys, 141.4 px slots. */
    private class Grid {
        val keyW = 125.6f
        val keyH = 143.8f
        val slotW = 141.4f
        val pitchH = 167.7f
        val chars = CharArray(26)
        val cx = FloatArray(26)
        val cy = FloatArray(26)

        init {
            val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            val rowStart = floatArrayOf(0.5f, 1.0f, 2.0f)
            var k = 0
            for ((r, row) in rows.withIndex()) {
                for ((i, c) in row.withIndex()) {
                    chars[k] = c
                    cx[k] = 10f + (rowStart[r] + i) * slotW
                    cy[k] = 200f + r * pitchH
                    k++
                }
            }
        }

        fun center(c: Char): Pair<Float, Float> {
            val k = chars.indexOf(c)
            return cx[k] to cy[k]
        }

        fun resolve(cal: AdaptiveTouchCalibrator, x: Float, y: Float): Char =
            chars[cal.resolveLetterCell(x, y, chars, cx, cy, keyW, keyH, slotW / 2f, pitchH / 2f)]

        /** Plain slot-grid hit test (what the keyboard did before calibration). */
        fun nominal(x: Float, y: Float): Char {
            var best = 0
            var bestScore = Float.MAX_VALUE
            for (k in chars.indices) {
                val s = maxOf(abs(x - cx[k]) / (slotW / 2f), abs(y - cy[k]) / (pitchH / 2f))
                if (s < bestScore) {
                    bestScore = s
                    best = k
                }
            }
            return chars[best]
        }
    }

    private val grid = Grid()

    @Test
    fun `seed encodes the right-thumb down-left drift on o p i u and stays within bounds`() {
        val cal = AdaptiveTouchCalibrator()
        val o = cal.offsetOf('o')
        val p = cal.offsetOf('p')
        assertTrue("o drifts left", o.dx < -0.05f)
        assertTrue("o drifts down", o.dy > 0.05f)
        assertTrue("p drifts left", p.dx < -0.1f)
        assertTrue("u drifts down", cal.offsetOf('u').dy > 0.1f)
        assertTrue("i drifts down", cal.offsetOf('i').dy > 0.05f)
        assertTrue("m drifts up", cal.offsetOf('m').dy < -0.05f)
        // q had n=8 in the export, below the n >= 20 bar
        assertEquals(AdaptiveTouchCalibrator.KeyOffset(0f, 0f), cal.offsetOf('q'))
        for (c in 'a'..'z') {
            val off = cal.offsetOf(c)
            assertTrue(abs(off.dx) <= AdaptiveTouchCalibrator.MAX_OFFSET)
            assertTrue(abs(off.dy) <= AdaptiveTouchCalibrator.MAX_OFFSET)
        }
    }

    @Test
    fun `zero offsets reproduce the plain slot grid exactly`() {
        val cal = AdaptiveTouchCalibrator(seedOffsets = emptyMap())
        var x = 0f
        while (x < 1440f) {
            var y = 120f
            while (y < 620f) {
                assertEquals("at ($x, $y)", grid.nominal(x, y), grid.resolve(cal, x, y))
                y += 9.7f
            }
            x += 7.3f
        }
    }

    @Test
    fun `disabled calibrator ignores offsets`() {
        val cal = AdaptiveTouchCalibrator()
        cal.enabled = false
        val (ix, iy) = grid.center('i')
        val boundaryX = ix + grid.slotW / 2f - 4f
        assertEquals('i', grid.resolve(cal, boundaryX, iy + 30f))
    }

    @Test
    fun `right-thumb miss just left of the i-o boundary resolves to o`() {
        val cal = AdaptiveTouchCalibrator()
        val (ix, iy) = grid.center('i')
        // 4 px left of the drawn i|o boundary and a bit low: nominally 'i', but o's cell has moved left/down.
        val x = ix + grid.slotW / 2f - 4f
        val y = iy + 30f
        assertEquals('i', grid.nominal(x, y))
        assertEquals('o', grid.resolve(cal, x, y))
    }

    @Test
    fun `key centers still resolve to their own key with seeded offsets`() {
        val cal = AdaptiveTouchCalibrator()
        for (c in 'a'..'z') {
            val (x, y) = grid.center(c)
            assertEquals(c, grid.resolve(cal, x, y))
        }
    }

    @Test
    fun `ema moves gently toward the scaled observation and is clamped`() {
        val cal = AdaptiveTouchCalibrator(seedOffsets = emptyMap(), emaAlpha = 0.1f)
        cal.observeTap('k', 0.5f, 0f)
        // one step: 0 + 0.1 * (0.6 * 0.5 - 0)
        assertEquals(0.03f, cal.offsetOf('k').dx, 1e-5f)
        repeat(500) { cal.observeTap('k', 0.5f, 0f) }
        assertEquals(AdaptiveTouchCalibrator.APPLY_GAIN * 0.5f, cal.offsetOf('k').dx, 1e-3f)

        repeat(500) { cal.observeTap('j', -1.5f, 1.5f) }
        assertEquals(-AdaptiveTouchCalibrator.MAX_OFFSET, cal.offsetOf('j').dx, 1e-6f)
        assertEquals(AdaptiveTouchCalibrator.MAX_OFFSET, cal.offsetOf('j').dy, 1e-6f)
    }

    @Test
    fun `outlier taps and non letters are ignored`() {
        val cal = AdaptiveTouchCalibrator(seedOffsets = emptyMap(), emaAlpha = 0.5f)
        val v = cal.version
        cal.observeTap('a', 2.5f, 0f)
        cal.observeTap('1', 0.2f, 0.2f)
        cal.observeTap('a', Float.NaN, 0f)
        assertEquals(AdaptiveTouchCalibrator.KeyOffset(0f, 0f), cal.offsetOf('a'))
        assertEquals(v, cal.version)
    }

    @Test
    fun `personal confusions lower the typed to intended substitution cost`() {
        val cal = AdaptiveTouchCalibrator()
        val baseIo = QwertyGeometry.substitutionCost('i', 'o')
        val io = cal.substitutionCost('i', 'o', baseIo)
        assertTrue("i->o (50x) is cheaper", io < baseIo)
        assertTrue(io >= baseIo * 0.8f - 1e-6f)
        // more evidence -> cheaper: i->o (50) vs j->u (8)
        val ju = cal.substitutionCost('j', 'u', QwertyGeometry.substitutionCost('j', 'u'))
        assertTrue(io / baseIo < ju / QwertyGeometry.substitutionCost('j', 'u'))
        // unseen pair keeps the base cost
        assertEquals(0.36f, cal.substitutionCost('q', 'w', 0.36f), 0f)
        // disabled -> base cost
        cal.enabled = false
        assertEquals(baseIo, cal.substitutionCost('i', 'o', baseIo), 0f)
    }

    @Test
    fun `substitutions are counted only between nearby keys`() {
        val cal = AdaptiveTouchCalibrator(seedOffsets = emptyMap(), seedConfusions = emptyMap())
        repeat(3) { cal.observeSubstitution('k', 'o') }
        cal.observeSubstitution('q', 'p')
        assertEquals(3, cal.confusionCount('k', 'o'))
        assertEquals(0, cal.confusionCount('q', 'p'))
        assertEquals(0, cal.confusionCount('o', 'k'))
        assertTrue(cal.substitutionCost('k', 'o', 0.44f) < 0.44f)
    }

    @Test
    fun `mistap observation shifts the intended key toward the touch`() {
        val cal = AdaptiveTouchCalibrator(seedOffsets = emptyMap(), seedConfusions = emptyMap(), emaAlpha = 1f)
        // Touch landed on the right part of 'i' (dx = +0.3) but the user meant 'o' one slot to the right.
        cal.observeSubstitution('i', 'o', dx = 0.3f, dy = 0.2f)
        val o = cal.offsetOf('o')
        // relative to o: 0.3 - 1.126 = -0.826 key widths, scaled by 0.6 then clamped
        assertEquals(-AdaptiveTouchCalibrator.MAX_OFFSET, o.dx, 1e-6f)
        assertEquals(0.6f * 0.2f, o.dy, 1e-5f)
    }

    @Test
    fun `serialize and restore round trip and reject malformed input`() {
        val a = AdaptiveTouchCalibrator()
        repeat(40) { a.observeTap('p', -0.4f, 0.1f) }
        a.observeSubstitution('l', 'p')
        val text = a.serialize()

        val b = AdaptiveTouchCalibrator(seedOffsets = emptyMap(), seedConfusions = emptyMap())
        assertTrue(b.restore(text))
        for (c in 'a'..'z') {
            assertEquals(a.offsetOf(c).dx, b.offsetOf(c).dx, 1e-4f)
            assertEquals(a.offsetOf(c).dy, b.offsetOf(c).dy, 1e-4f)
        }
        assertEquals(a.confusionCount('l', 'p'), b.confusionCount('l', 'p'))
        assertEquals(a.confusionCount('i', 'o'), b.confusionCount('i', 'o'))

        val before = b.serialize()
        assertFalse(b.restore("v2|junk"))
        assertFalse(b.restore("v1|0,0|"))
        assertFalse(b.restore(null))
        assertEquals(before, b.serialize())
    }

    @Test
    fun `reset returns to the seed after learning`() {
        val cal = AdaptiveTouchCalibrator()
        val seeded = cal.serialize()
        repeat(200) { cal.observeTap('o', 0.9f, -0.9f) }
        cal.observeSubstitution('a', 's')
        assertNotEquals(seeded, cal.serialize())
        cal.resetToSeed()
        assertEquals(seeded, cal.serialize())
    }

    @Test
    fun `word buffer learns from clean words only`() {
        val cal = AdaptiveTouchCalibrator(seedOffsets = emptyMap(), seedConfusions = emptyMap(), emaAlpha = 1f)
        val buf = AdaptiveTouchCalibrator.WordTapBuffer(cal)

        buf.startWord()
        buf.onLetterTap('h', 0.1f, 0.2f)
        buf.onLetterTap('i', -0.1f, 0.3f)
        buf.onWordCommitted("hi", "hi")
        assertEquals(0.6f * 0.1f, cal.offsetOf('h').dx, 1e-5f)
        assertEquals(0.6f * 0.3f, cal.offsetOf('i').dy, 1e-5f)

        // Mismatched taps (e.g. a long-press character) are not learned
        buf.startWord()
        buf.onLetterTap('o', 0.4f, 0.4f)
        buf.markUntracked()
        buf.onWordCommitted("ok", "ok")
        assertEquals(0f, cal.offsetOf('o').dx, 0f)
    }

    @Test
    fun `word buffer records X backspace Y as a mistap`() {
        val cal = AdaptiveTouchCalibrator(seedOffsets = emptyMap(), seedConfusions = emptyMap())
        val buf = AdaptiveTouchCalibrator.WordTapBuffer(cal)
        buf.startWord()
        buf.onLetterTap('g', 0f, 0f)
        buf.onLetterTap('i', 0.45f, 0.3f)
        buf.onBackspace()
        buf.onLetterTap('o', 0f, 0f)
        assertEquals(1, cal.confusionCount('i', 'o'))

        // Two backspaces in a row are ambiguous and not counted
        buf.onLetterTap('k', 0f, 0f)
        buf.onBackspace()
        buf.onBackspace()
        buf.onLetterTap('l', 0f, 0f)
        assertEquals(0, cal.confusionCount('k', 'l'))
    }

    @Test
    fun `single letter autocorrection is learned only if not reverted`() {
        val cal = AdaptiveTouchCalibrator(seedOffsets = emptyMap(), seedConfusions = emptyMap())
        val buf = AdaptiveTouchCalibrator.WordTapBuffer(cal)

        // "ckear" -> "clear" (typed k, meant l), then reverted with Backspace
        buf.startWord()
        "ckear".forEach { buf.onLetterTap(it, 0f, 0f) }
        buf.onWordCommitted("ckear", "clear")
        buf.onAutocorrectReverted()
        buf.startWord()
        assertEquals(0, cal.confusionCount('k', 'l'))

        // Same correction kept: counted when the next word starts
        "ckear".forEach { buf.onLetterTap(it, 0f, 0f) }
        buf.onWordCommitted("ckear", "clear")
        assertEquals(0, cal.confusionCount('k', 'l'))
        buf.startWord()
        assertEquals(1, cal.confusionCount('k', 'l'))
    }
}
