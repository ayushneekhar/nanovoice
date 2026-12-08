package com.nanovoice.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class AudioProcessingTest {

    @Test
    fun `silence trimmer returns empty array for pure silence`() {
        val silent = FloatArray(16_000) { 0.0005f }
        val trimmed = SilenceTrimmer.trim(silent)
        assertEquals(0, trimmed.size)
    }

    @Test
    fun `silence trimmer strips leading and trailing silence with margin`() {
        // 3 seconds total: 1s silence + 1s 440Hz tone + 1s silence
        val sr = 16_000
        val audio = FloatArray(sr * 3)
        for (i in sr until sr * 2) {
            audio[i] = (0.3 * sin(2.0 * PI * 440.0 * i / sr)).toFloat()
        }

        val trimmed = SilenceTrimmer.trim(audio, marginSamples = 1600)
        // Should be roughly 1.0s tone + 0.1s leading margin + 0.1s trailing margin = ~1.2s (19200 samples)
        assertTrue("Expected trimmed length around 19200, got ${trimmed.size}", trimmed.size in 18_500..20_500)
    }

    @Test
    fun `chunker keeps short audio in a single chunk`() {
        val audio = FloatArray(16_000 * 10) { 0.1f }
        val chunks = AudioChunker.split(audio)
        assertEquals(1, chunks.size)
        assertEquals(audio.size, chunks[0].size)
    }

    @Test
    fun `chunker splits long audio at minimum energy valley in boundary search window`() {
        // 40 seconds of loud signal, with a quiet pause at 32.0s..32.5s (inside [30s, 35s] search window)
        val sr = 16_000
        val total = sr * 40
        val audio = FloatArray(total) { i ->
            if (i in (sr * 32)..(sr * 32 + sr / 2)) {
                0.0f
            } else {
                0.4f
            }
        }

        val chunks = AudioChunker.split(
            audio = audio,
            maxChunkSamples = 560_000, // 35s
            boundarySearchSamples = 80_000, // 5s
            energyWindowSamples = 1_600 // 100ms
        )

        assertEquals(2, chunks.size)
        // First chunk should end right inside the silent gap [32.0s, 32.5s]
        assertTrue(
            "Expected first chunk boundary in silent valley (512000..520000), got ${chunks[0].size}",
            chunks[0].size in (sr * 32)..(sr * 32 + sr / 2)
        )
        assertEquals(total, chunks[0].size + chunks[1].size)
    }
}
