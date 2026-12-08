package com.nanovoice.app.asr

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * In-place Radix-2 Cooley-Tukey FFT optimized for fixed power-of-two sizes (n = 512).
 * Precomputes bit-reversal indices and twiddle factors once for zero per-frame allocations.
 */
class Radix2Fft(val size: Int) {
    private val bitReverse: IntArray
    private val cosTable: DoubleArray
    private val sinTable: DoubleArray

    init {
        require(size > 0 && (size and (size - 1)) == 0) {
            "FFT size must be a power of 2, got $size"
        }
        val levels = Integer.numberOfTrailingZeros(size)
        bitReverse = IntArray(size) { i ->
            var x = i
            var r = 0
            for (b in 0 until levels) {
                r = (r shl 1) or (x and 1)
                x = x ushr 1
            }
            r
        }
        val half = size / 2
        cosTable = DoubleArray(half) { k -> cos(-2.0 * PI * k / size) }
        sinTable = DoubleArray(half) { k -> sin(-2.0 * PI * k / size) }
    }

    /**
     * Computes forward DFT in-place on [real] and [imag] arrays of length [size].
     */
    fun forward(real: DoubleArray, imag: DoubleArray) {
        // Bit-reversal permutation
        for (i in 0 until size) {
            val j = bitReverse[i]
            if (j > i) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }

        // Iterative Cooley-Tukey butterflies
        var step = 2
        while (step <= size) {
            val halfStep = step ushr 1
            val tableStep = size / step
            var i = 0
            while (i < size) {
                var k = 0
                for (j in i until i + halfStep) {
                    val c = cosTable[k]
                    val s = sinTable[k]
                    val l = j + halfStep
                    val tRe = real[l] * c - imag[l] * s
                    val tIm = real[l] * s + imag[l] * c
                    real[l] = real[j] - tRe
                    imag[l] = imag[j] - tIm
                    real[j] += tRe
                    imag[j] += tIm
                    k += tableStep
                }
                i += step
            }
            step = step shl 1
        }
    }
}
