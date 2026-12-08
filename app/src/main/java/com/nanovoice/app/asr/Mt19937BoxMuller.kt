package com.nanovoice.app.asr

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deterministic MT19937 PRNG + float32 Box-Muller normal generator in groups of 16,
 * matching FORMAT.md's reference dither specification (seeded by waveform sample count).
 */
class Mt19937BoxMuller(seed: Long) {
    private val mt = IntArray(N)
    private var index = N

    init {
        mt[0] = (seed and 0xFFFFFFFFL).toInt()
        for (i in 1 until N) {
            val prev = mt[i - 1]
            mt[i] = (1812433253 * (prev xor (prev ushr 30)) + i)
        }
        index = N
    }

    fun nextUInt32(): Long {
        if (index >= N) {
            twist()
        }
        var y = mt[index++]
        y = y xor (y ushr 11)
        y = y xor ((y shl 7) and 0x9D2C5680.toInt())
        y = y xor ((y shl 15) and 0xEFC60000.toInt())
        y = y xor (y ushr 18)
        return y.toLong() and 0xFFFFFFFFL
    }

    private fun twist() {
        for (i in 0 until N) {
            val y = (mt[i] and UPPER_MASK) or (mt[(i + 1) % N] and LOWER_MASK)
            var next = mt[(i + M) % N] xor (y ushr 1)
            if ((y and 1) != 0) {
                next = next xor MATRIX_A
            }
            mt[i] = next
        }
        index = 0
    }

    private fun nextUniformFloat32(): Float {
        // Low-24-bit uniform in [0, 1)
        val low24 = (nextUInt32() and 0xFFFFFFL).toInt()
        return low24 * (1.0f / 16_777_216.0f)
    }

    private fun fillGroup16(dest: FloatArray, offset: Int) {
        for (i in 0 until 16) {
            dest[offset + i] = nextUniformFloat32()
        }
        // Box-Muller on pairs (j, j+8) matching PyTorch's normal_fill_16 layout
        for (j in 0 until 8) {
            val u1 = 1.0f - dest[offset + j]
            val u2 = dest[offset + j + 8]
            val r = sqrt(-2.0 * ln(u1.toDouble())).toFloat()
            val theta = (2.0 * PI * u2.toDouble())
            dest[offset + j] = (r * cos(theta)).toFloat()
            dest[offset + j + 8] = (r * sin(theta)).toFloat()
        }
    }

    /**
     * Generates [count] standard normal float32 values in groups of 16,
     * with a regenerated final group when [count] is not a multiple of 16.
     */
    fun nextNormals(count: Int): FloatArray {
        val out = FloatArray(count)
        var pos = 0
        while (pos + 16 <= count) {
            fillGroup16(out, pos)
            pos += 16
        }
        val rem = count - pos
        if (rem > 0) {
            val tail = FloatArray(16)
            fillGroup16(tail, 0)
            System.arraycopy(tail, 0, out, pos, rem)
        }
        return out
    }

    companion object {
        private const val N = 624
        private const val M = 397
        private const val MATRIX_A = 0x9908B0DF.toInt()
        private const val UPPER_MASK = 0x80000000.toInt()
        private const val LOWER_MASK = 0x7FFFFFFF
    }
}
