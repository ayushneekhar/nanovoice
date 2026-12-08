package com.nanovoice.app.asr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class AudioFrontendTest {

    @Test
    fun `radix2 fft matches naive dft on 512-point composite signal`() {
        val n = 512
        val fft = Radix2Fft(n)
        val re = DoubleArray(n) { i ->
            0.7 * sin(2.0 * PI * 7.0 * i / n) + 0.3 * cos(2.0 * PI * 31.0 * i / n)
        }
        val im = DoubleArray(n)
        val inputCopy = re.copyOf()

        fft.forward(re, im)

        for (k in listOf(0, 1, 7, 31, 128, 256)) {
            var refRe = 0.0
            var refIm = 0.0
            for (t in 0 until n) {
                val ang = -2.0 * PI * k * t / n
                refRe += inputCopy[t] * cos(ang)
                refIm += inputCopy[t] * sin(ang)
            }
            assertEquals("Real mismatch at bin $k", refRe, re[k], 1e-9)
            assertEquals("Imag mismatch at bin $k", refIm, im[k], 1e-9)
        }
    }

    @Test
    fun `frontend matches golden python reference with real frontend f32`() {
        val stream = javaClass.classLoader!!.getResourceAsStream("frontend.f32")
        assertNotNull("frontend.f32 test resource must exist", stream)

        val frontend = AudioFrontend.loadFromStream(stream!!)

        // Exact same 800-sample (50 ms) composite test signal used to compute the Python DFT reference
        val n = 800
        val audio = FloatArray(n) { t ->
            (0.5 * sin(2.0 * PI * 440.0 * t / 16000.0) +
                0.25 * sin(2.0 * PI * 1200.0 * t / 16000.0)).toFloat()
        }

        // Zero dither for exact deterministic DFT parity verification
        val result = frontend.computeFeatures(audio, ditherScale = 0f)

        assertEquals(5, result.validFrames)
        assertEquals(6, result.numFrames)
        assertEquals(128, result.numBins)
        assertEquals(6 * 128, result.features.size)
        assertArrayEquals(
            booleanArrayOf(true, true, true, true, true, false),
            result.attentionMask
        )

        // Golden values computed via pure-Python naive DFT + real frontend.f32
        val expectedFrame0Bins0To7 = floatArrayOf(
            1.313736f, 1.364469f, 1.401583f, 1.438638f,
            1.329668f, 1.322701f, 1.312532f, 1.561358f
        )
        val expectedFrame2Bins0To7 = floatArrayOf(
            -0.887549f, -0.858435f, -0.837837f, -0.856536f,
            -0.973544f, -0.979269f, -0.984178f, -0.841018f
        )
        val expectedFrame2Bins60To67 = floatArrayOf(
            -0.99003f, -1.001007f, -0.98234f, -0.996198f,
            -1.008356f, -1.002901f, -0.999593f, -1.004504f
        )
        val expectedFrame4Bins120To127 = floatArrayOf(
            0.131725f, 0.12985f, 0.128024f, 0.127631f,
            0.12553f, 0.125189f, 0.124566f, 0.123859f
        )

        for (m in 0 until 8) {
            assertEquals("f=0,m=$m", expectedFrame0Bins0To7[m], result.features[0 * 128 + m], 1e-4f)
            assertEquals("f=2,m=$m", expectedFrame2Bins0To7[m], result.features[2 * 128 + m], 1e-4f)
            assertEquals("f=2,m=${60 + m}", expectedFrame2Bins60To67[m], result.features[2 * 128 + 60 + m], 1e-4f)
            assertEquals("f=4,m=${120 + m}", expectedFrame4Bins120To127[m], result.features[4 * 128 + 120 + m], 1e-4f)
        }

        // Additional padded frame (index 5) must be strictly zero
        for (m in 0 until 128) {
            assertEquals(0f, result.features[5 * 128 + m], 0f)
        }
    }

    @Test
    fun `frontend with default dither is deterministic and produces finite normalized features`() {
        val stream = javaClass.classLoader!!.getResourceAsStream("frontend.f32")!!
        val frontend = AudioFrontend.loadFromStream(stream)
        val silence = FloatArray(1600) // 100 ms silence

        val r1 = frontend.computeFeatures(silence)
        val r2 = frontend.computeFeatures(silence)

        assertArrayEquals(r1.features, r2.features, 0f)
        for (v in r1.features) {
            assertFalse("Feature must not be NaN", v.isNaN())
            assertFalse("Feature must not be Infinite", v.isInfinite())
        }
        assertEquals(10, r1.validFrames)
        assertEquals(11, r1.numFrames)
    }

    @Test
    fun `mt19937 box-muller is deterministic and roughly standard normal`() {
        val count = 10_005 // intentionally not a multiple of 16
        val a = Mt19937BoxMuller(count.toLong()).nextNormals(count)
        val b = Mt19937BoxMuller(count.toLong()).nextNormals(count)

        assertArrayEquals(a, b, 0f)

        var sum = 0.0
        for (v in a) sum += v
        val mean = sum / count

        var varSum = 0.0
        for (v in a) {
            val d = v - mean
            varSum += d * d
        }
        val std = sqrt(varSum / (count - 1))

        assertTrue("Mean $mean should be near 0", abs(mean) < 0.05)
        assertTrue("Std $std should be near 1", abs(std - 1.0) < 0.05)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `frontend rejects audio shorter than 2 frames`() {
        val stream = javaClass.classLoader!!.getResourceAsStream("frontend.f32")!!
        val frontend = AudioFrontend.loadFromStream(stream)
        frontend.computeFeatures(FloatArray(200))
    }
}
