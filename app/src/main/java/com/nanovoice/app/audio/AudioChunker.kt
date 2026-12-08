package com.nanovoice.app.audio

import kotlin.math.max
import kotlin.math.min

/**
 * Splits long waveforms (> maxChunkSamples, default 35 s) into bounded chunks
 * using the exact energy-minimum boundary search specified in FORMAT.md / manifest.json.
 */
object AudioChunker {
    const val DEFAULT_MAX_CHUNK_SAMPLES = 560_000
    const val DEFAULT_BOUNDARY_SEARCH_SAMPLES = 80_000
    const val DEFAULT_ENERGY_WINDOW_SAMPLES = 1_600

    fun split(
        audio: FloatArray,
        maxChunkSamples: Int = DEFAULT_MAX_CHUNK_SAMPLES,
        boundarySearchSamples: Int = DEFAULT_BOUNDARY_SEARCH_SAMPLES,
        energyWindowSamples: Int = DEFAULT_ENERGY_WINDOW_SAMPLES
    ): List<FloatArray> {
        if (audio.isEmpty()) return emptyList()
        if (audio.size <= maxChunkSamples) return listOf(audio)

        val chunks = ArrayList<FloatArray>()
        var start = 0
        while (start < audio.size) {
            var end = min(start + maxChunkSamples, audio.size)
            if (end < audio.size) {
                val searchStart = max(start, end - boundarySearchSamples)
                val limit = end - energyWindowSamples
                var bestOffset = -1
                var bestEnergy = Double.POSITIVE_INFINITY

                var offset = searchStart
                while (offset < limit) {
                    var sumSq = 0.0
                    val windowEnd = offset + energyWindowSamples
                    for (i in offset until windowEnd) {
                        val s = audio[i].toDouble()
                        sumSq += s * s
                    }
                    val meanSq = sumSq / energyWindowSamples
                    if (meanSq < bestEnergy) {
                        bestEnergy = meanSq
                        bestOffset = offset
                    }
                    offset += energyWindowSamples
                }

                end = if (bestOffset >= 0) bestOffset else (searchStart + end) / 2
                if (end <= start) {
                    end = min(start + maxChunkSamples, audio.size)
                }
            }
            chunks.add(audio.copyOfRange(start, end))
            start = end
        }
        return chunks
    }
}
