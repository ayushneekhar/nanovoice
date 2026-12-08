package com.nanovoice.app.asr

import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln
import kotlin.math.sqrt

data class FrontendFeatures(
    /** Row-major float32 array representing shape [1, numFrames, numBins]. */
    val features: FloatArray,
    /** Boolean attention mask representing shape [1, numFrames] (true for valid frames, false for padded frame). */
    val attentionMask: BooleanArray,
    val numFrames: Int,
    val validFrames: Int,
    val numBins: Int
)

/**
 * Pure-Kotlin audio preprocessing frontend matching FORMAT.md, frontend.f32, and validate_onnx.py / transcribe.py:
 * - Mono 16 kHz float32 PCM
 * - Seeded normal dither (1e-5) + preemphasis (x[t] - 0.97 * x[t-1])
 * - Centered 400-sample nonperiodic Hann window, zero-padded outside waveform, symmetric padding into 512-pt FFT
 * - 257-bin power spectrum multiplied by 128x257 mel filterbank from frontend.f32
 * - log(energy + 2^-24)
 * - Per-bin valid-frame mean & sample standard deviation (+ 1e-5) normalization; extra padded frame zeroed
 */
class AudioFrontend(
    private val window: FloatArray,
    private val melMatrix: FloatArray,
    val featureBins: Int = DEFAULT_FEATURE_BINS,
    val fftSize: Int = DEFAULT_FFT_SIZE,
    val windowSize: Int = DEFAULT_WINDOW_SIZE,
    val hopSize: Int = DEFAULT_HOP_SIZE,
    val dither: Float = DEFAULT_DITHER,
    val preemphasis: Float = DEFAULT_PREEMPHASIS
) {
    private val spectrumBins = fftSize / 2 + 1 // 257
    private val symmetricPadLeft = (fftSize - windowSize) / 2 // 56
    private val halfWindow = windowSize / 2 // 200
    private val fft = Radix2Fft(fftSize)

    init {
        require(window.size == windowSize) {
            "Expected window of length $windowSize, got ${window.size}"
        }
        require(melMatrix.size == featureBins * spectrumBins) {
            "Expected melMatrix of length ${featureBins * spectrumBins}, got ${melMatrix.size}"
        }
    }

    fun computeFeatures(
        audio: FloatArray,
        ditherScale: Float = this.dither
    ): FrontendFeatures {
        val count = audio.size
        val validFrames = count / hopSize
        require(validFrames >= 2) {
            "Audio must contain at least two feature frames (${2 * hopSize} samples / 20 ms), got $count samples."
        }

        // 1. Copy waveform, add deterministic normal dither, apply preemphasis
        val processed = FloatArray(count)
        if (ditherScale > 0f) {
            val noise = Mt19937BoxMuller(count.toLong()).nextNormals(count)
            for (i in 0 until count) {
                processed[i] = audio[i] + ditherScale * noise[i]
            }
        } else {
            System.arraycopy(audio, 0, processed, 0, count)
        }

        // Apply x[t] - 0.97 * x[t-1] in reverse so it runs in-place while retaining x[0]
        if (preemphasis != 0f) {
            for (t in count - 1 downTo 1) {
                processed[t] = processed[t] - preemphasis * processed[t - 1]
            }
        }

        // 2. Compute STFT power spectrum -> mel filterbank -> log(energy + 2^-24)
        // torch.stft(..., center=True, pad_mode="constant") produces validFrames + 1 frames
        val totalFrames = validFrames + 1
        val features = FloatArray(totalFrames * featureBins)
        val re = DoubleArray(fftSize)
        val im = DoubleArray(fftSize)
        val power = DoubleArray(spectrumBins)

        for (f in 0 until totalFrames) {
            re.fill(0.0)
            im.fill(0.0)

            val center = f * hopSize
            val srcStart = center - halfWindow
            for (i in 0 until windowSize) {
                val srcIdx = srcStart + i
                if (srcIdx in 0 until count) {
                    re[symmetricPadLeft + i] = processed[srcIdx].toDouble() * window[i].toDouble()
                }
            }

            fft.forward(re, im)

            for (k in 0 until spectrumBins) {
                val rk = re[k]
                val ik = im[k]
                power[k] = rk * rk + ik * ik
            }

            val frameOffset = f * featureBins
            for (m in 0 until featureBins) {
                var energy = 0.0
                val melRowOffset = m * spectrumBins
                for (k in 0 until spectrumBins) {
                    val w = melMatrix[melRowOffset + k]
                    if (w != 0f) {
                        energy += w.toDouble() * power[k]
                    }
                }
                features[frameOffset + m] = ln(energy + LOG_EPSILON).toFloat()
            }
        }

        // 3. Per-bin normalization over validFrames using sample standard deviation (N - 1) + 1e-5
        val invValid = 1.0 / validFrames
        val invValidMinusOne = 1.0 / (validFrames - 1)

        for (m in 0 until featureBins) {
            var sum = 0.0
            for (f in 0 until validFrames) {
                sum += features[f * featureBins + m].toDouble()
            }
            val mean = sum * invValid

            var varSum = 0.0
            for (f in 0 until validFrames) {
                val diff = features[f * featureBins + m].toDouble() - mean
                varSum += diff * diff
            }
            val std = sqrt(varSum * invValidMinusOne) + NORM_EPSILON
            val invStd = 1.0 / std

            for (f in 0 until validFrames) {
                val idx = f * featureBins + m
                features[idx] = ((features[idx].toDouble() - mean) * invStd).toFloat()
            }
            // Zero the additional padded frame
            features[validFrames * featureBins + m] = 0f
        }

        val attentionMask = BooleanArray(totalFrames) { f -> f < validFrames }
        return FrontendFeatures(
            features = features,
            attentionMask = attentionMask,
            numFrames = totalFrames,
            validFrames = validFrames,
            numBins = featureBins
        )
    }

    companion object {
        const val DEFAULT_FEATURE_BINS = 128
        const val DEFAULT_FFT_SIZE = 512
        const val DEFAULT_WINDOW_SIZE = 400
        const val DEFAULT_HOP_SIZE = 160
        const val DEFAULT_DITHER = 1e-5f
        const val DEFAULT_PREEMPHASIS = 0.97f

        private const val LOG_EPSILON = 5.9604644775390625e-8 // 2^-24
        private const val NORM_EPSILON = 1e-5

        fun loadFromFile(
            file: File,
            featureBins: Int = DEFAULT_FEATURE_BINS,
            fftSize: Int = DEFAULT_FFT_SIZE,
            windowSize: Int = DEFAULT_WINDOW_SIZE,
            hopSize: Int = DEFAULT_HOP_SIZE,
            dither: Float = DEFAULT_DITHER,
            preemphasis: Float = DEFAULT_PREEMPHASIS
        ): AudioFrontend = FileInputStream(file).use {
            loadFromStream(it, featureBins, fftSize, windowSize, hopSize, dither, preemphasis)
        }

        fun loadFromStream(
            stream: InputStream,
            featureBins: Int = DEFAULT_FEATURE_BINS,
            fftSize: Int = DEFAULT_FFT_SIZE,
            windowSize: Int = DEFAULT_WINDOW_SIZE,
            hopSize: Int = DEFAULT_HOP_SIZE,
            dither: Float = DEFAULT_DITHER,
            preemphasis: Float = DEFAULT_PREEMPHASIS
        ): AudioFrontend {
            val rawBytes = stream.readBytes()
            val expectedFloats = windowSize + featureBins * (fftSize / 2 + 1)
            val expectedBytes = expectedFloats * 4
            require(rawBytes.size == expectedBytes) {
                "Invalid frontend.f32 size: expected $expectedBytes bytes, got ${rawBytes.size}"
            }
            val buf = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val window = FloatArray(windowSize)
            buf.get(window)
            val melMatrix = FloatArray(featureBins * (fftSize / 2 + 1))
            buf.get(melMatrix)
            return AudioFrontend(
                window = window,
                melMatrix = melMatrix,
                featureBins = featureBins,
                fftSize = fftSize,
                windowSize = windowSize,
                hopSize = hopSize,
                dither = dither,
                preemphasis = preemphasis
            )
        }
    }
}
