package com.nanovoice.app.data

import com.nanovoice.app.asr.OnnxTranscriptionEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.FloatBuffer
import java.nio.charset.StandardCharsets

class ModelManifestAndSpecTest {

    @Test
    fun `manifest parses prompts and parameters cleanly`() {
        val json = """
            {
              "sample_rate": 16000,
              "feature_bins": 128,
              "fft_size": 512,
              "window_size": 400,
              "hop_size": 160,
              "dither": 1e-5,
              "preemphasis": 0.97,
              "max_chunk_samples": 560000,
              "boundary_search_samples": 80000,
              "energy_window_samples": 1600,
              "eos_token_id": 3,
              "max_length": 512,
              "prompts": {
                "auto": {
                  "verbatim": [13764, 7, 4, 5, 221, 21],
                  "clean": [13764, 7, 4, 5, 222, 21]
                },
                "en": {
                  "verbatim": [13764, 7, 4, 5, 221, 62],
                  "clean": [13764, 7, 4, 5, 222, 62]
                }
              }
            }
        """.trimIndent()

        val manifest = ModelManifest.loadFromStream(
            ByteArrayInputStream(json.toByteArray(StandardCharsets.UTF_8))
        )

        assertEquals(16000, manifest.sampleRate)
        assertEquals(3, manifest.eosTokenId)
        assertEquals(512, manifest.maxLength)
        assertArrayEquals(
            intArrayOf(13764, 7, 4, 5, 222, 21),
            manifest.promptFor(LanguageOption.AUTO, TranscriptMode.CLEAN)
        )
        assertArrayEquals(
            intArrayOf(13764, 7, 4, 5, 221, 62),
            manifest.promptFor(LanguageOption.EN, TranscriptMode.VERBATIM)
        )
    }

    @Test
    fun `default manifest has prompts for all 14 languages plus auto`() {
        val manifest = ModelManifest()
        for (lang in LanguageOption.entries) {
            for (mode in TranscriptMode.entries) {
                val prompt = manifest.promptFor(lang, mode)
                assertEquals("Prompt for $lang/$mode must have 6 tokens", 6, prompt.size)
                assertEquals(13764, prompt[0])
                assertEquals(if (mode == TranscriptMode.CLEAN) 222 else 221, prompt[4])
            }
        }
    }

    @Test
    fun `sha256sums parser extracts exact hashes and paths`() {
        val sample = """
            fe3f063d2258a27134566fab12b2c003671ca0dec66fd292781956a0c2a1b14e   manifest.json
            8447360f0ff3d0996b83f4864ff0e4a01649c5e06225a7fa4a8b222d72f22870   encoder/model.onnx.data
        """.trimIndent()

        val map = ModelSpec.parseSha256Sums(sample)
        assertEquals(2, map.size)
        assertEquals(
            "fe3f063d2258a27134566fab12b2c003671ca0dec66fd292781956a0c2a1b14e",
            map["manifest.json"]
        )
        assertEquals(
            "8447360f0ff3d0996b83f4864ff0e4a01649c5e06225a7fa4a8b222d72f22870",
            map["encoder/model.onnx.data"]
        )
        assertEquals(10, ModelSpec.REQUIRED_FILES.size)
        assertTrue(ModelSpec.TOTAL_BYTES > 450_000_000L)
    }

    @Test
    fun `language option maps bcp47 tags and falls back to auto`() {
        assertEquals(LanguageOption.EN, LanguageOption.fromCode("en-US"))
        assertEquals(LanguageOption.ZH, LanguageOption.fromCode("zh_CN"))
        assertEquals(LanguageOption.JA, LanguageOption.fromCode("JA"))
        assertEquals(LanguageOption.AUTO, LanguageOption.fromCode("xx-YY"))
        assertEquals(LanguageOption.AUTO, LanguageOption.fromCode(null))
    }

    @Test
    fun `engine helper canonicalName and argmaxFloatBuffer work accurately`() {
        assertEquals(
            "cache.self_attention_cache.layers.0.keys",
            OnnxTranscriptionEngine.canonicalName("input.cache.self_attention_cache.layers.0.keys")
        )
        assertEquals(
            "cache.self_attention_cache.layers.0.keys",
            OnnxTranscriptionEngine.canonicalName("output.cache.self_attention_cache.layers.0.keys")
        )
        val buf = FloatBuffer.wrap(floatArrayOf(-2.5f, 0.1f, 9.4f, 9.39f, -10f))
        assertEquals(2, OnnxTranscriptionEngine.argmaxFloatBuffer(buf))
    }
}
