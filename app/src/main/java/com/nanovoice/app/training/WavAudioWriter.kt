package com.nanovoice.app.training

import com.nanovoice.app.audio.SilenceTrimmer
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class AudioSignalStats(
    val rmsDb: Float,
    val peakAmp: Float,
    val durationMs: Long
)

/**
 * Pure-Kotlin 16 kHz mono 16-bit PCM WAV writer and audio-level analyzer for ASR fine-tuning clips.
 */
object WavAudioWriter {
    const val DEFAULT_SAMPLE_RATE = 16_000
    const val DEFAULT_PAD_MS = 150
    const val WAV_HEADER_BYTES = 44
    const val SPEECH_ATTEMPT_RMS_DB_THRESHOLD = -42f
    const val SPEECH_ATTEMPT_PEAK_THRESHOLD = 0.025f
    const val MIN_EMPTY_SPEECH_DURATION_MS = 250L

    fun computeStats(samples: FloatArray, sampleRate: Int = DEFAULT_SAMPLE_RATE): AudioSignalStats {
        if (samples.isEmpty() || sampleRate <= 0) {
            return AudioSignalStats(rmsDb = -90f, peakAmp = 0f, durationMs = 0L)
        }
        var sumSq = 0.0
        var peak = 0f
        for (s in samples) {
            val a = abs(s)
            if (a > peak) peak = a
            sumSq += s.toDouble() * s.toDouble()
        }
        val rms = sqrt(sumSq / samples.size).toFloat()
        val rmsDb = if (rms > 1e-5f) {
            (20.0 * log10(rms.toDouble())).toFloat().coerceIn(-90f, 0f)
        } else {
            -90f
        }
        val durationMs = (samples.size.toLong() * 1000L) / sampleRate.toLong()
        return AudioSignalStats(
            rmsDb = round2(rmsDb),
            peakAmp = round4(peak.coerceIn(0f, 1f)),
            durationMs = durationMs
        )
    }

    /**
     * Trims leading/trailing silence while retaining ~[padMs] (150 ms) natural padding around speech.
     */
    fun trimWithPadding(
        rawSamples: FloatArray,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        padMs: Int = DEFAULT_PAD_MS
    ): FloatArray {
        if (rawSamples.isEmpty()) return FloatArray(0)
        val marginSamples = ((padMs.toLong() * sampleRate.toLong()) / 1000L).toInt().coerceAtLeast(0)
        return SilenceTrimmer.trim(
            samples = rawSamples,
            marginSamples = marginSamples
        )
    }

    /**
     * Returns true when audio energy indicates the user actually spoke (rather than accidental silence).
     */
    fun hasProbableSpeech(stats: AudioSignalStats): Boolean {
        if (stats.durationMs < MIN_EMPTY_SPEECH_DURATION_MS) return false
        return stats.rmsDb >= SPEECH_ATTEMPT_RMS_DB_THRESHOLD ||
            stats.peakAmp >= SPEECH_ATTEMPT_PEAK_THRESHOLD
    }

    /**
     * Writes 16-bit signed little-endian mono PCM WAV directly to [outputFile].
     */
    fun writePcm16MonoWav(
        samples: FloatArray,
        outputFile: File,
        sampleRate: Int = DEFAULT_SAMPLE_RATE
    ) {
        outputFile.parentFile?.mkdirs()
        BufferedOutputStream(FileOutputStream(outputFile), 16_384).use { out ->
            writePcm16MonoWav(samples, out, sampleRate)
        }
    }

    fun writePcm16MonoWav(
        samples: FloatArray,
        out: OutputStream,
        sampleRate: Int = DEFAULT_SAMPLE_RATE
    ) {
        val numChannels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * numChannels * (bitsPerSample / 8)
        val blockAlign = numChannels * (bitsPerSample / 8)
        val dataSize = samples.size * 2
        val chunkSize = 36 + dataSize

        // RIFF header
        out.write('R'.code)
        out.write('I'.code)
        out.write('F'.code)
        out.write('F'.code)
        writeIntLE(out, chunkSize)
        out.write('W'.code)
        out.write('A'.code)
        out.write('V'.code)
        out.write('E'.code)

        // fmt subchunk
        out.write('f'.code)
        out.write('m'.code)
        out.write('t'.code)
        out.write(' '.code)
        writeIntLE(out, 16) // PCM fmt chunk size
        writeShortLE(out, 1) // AudioFormat = 1 (PCM)
        writeShortLE(out, numChannels)
        writeIntLE(out, sampleRate)
        writeIntLE(out, byteRate)
        writeShortLE(out, blockAlign)
        writeShortLE(out, bitsPerSample)

        // data subchunk
        out.write('d'.code)
        out.write('a'.code)
        out.write('t'.code)
        out.write('a'.code)
        writeIntLE(out, dataSize)

        // PCM16 little-endian samples
        val chunkBuf = ByteArray(4096)
        var pos = 0
        for (sample in samples) {
            val clamped = sample.coerceIn(-1f, 1f)
            val pcm = (clamped * 32767f).roundToInt().coerceIn(-32768, 32767)
            chunkBuf[pos++] = (pcm and 0xFF).toByte()
            chunkBuf[pos++] = ((pcm ushr 8) and 0xFF).toByte()
            if (pos >= chunkBuf.size) {
                out.write(chunkBuf, 0, pos)
                pos = 0
            }
        }
        if (pos > 0) {
            out.write(chunkBuf, 0, pos)
        }
        out.flush()
    }

    private fun writeIntLE(out: OutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writeShortLE(out: OutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
    private fun round4(v: Float): Float = (v * 10_000f).roundToInt() / 10_000f
}
