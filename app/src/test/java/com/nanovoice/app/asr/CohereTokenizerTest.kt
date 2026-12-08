package com.nanovoice.app.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class CohereTokenizerTest {

    private val sampleTokenizerJson = """
        {
          "version": "1.0",
          "normalizer": {"type": "Sequence", "normalizers": [{"type": "Precompiled", "precompiled_charsmap": "AAAA"}]},
          "added_tokens": [
            {"id": 0, "content": "<unk>", "special": true},
            {"id": 1, "content": "<|nospeech|>", "special": true},
            {"id": 3, "content": "<|endoftext|>", "special": true},
            {"id": 4, "content": "<|startoftranscript|>", "special": true},
            {"id": 222, "content": "<|clean|>", "special": true}
          ],
          "model": {
            "type": "BPE",
            "byte_fallback": true,
            "vocab": {
              "<unk>": 0,
              "<|nospeech|>": 1,
              "<|endoftext|>": 3,
              "<0xE2>": 481,
              "<0x9C>": 411,
              "<0x93>": 402,
              "<0xC3>": 450,
              "<0xA9>": 424,
              "▁Hello": 1000,
              ",": 1001,
              "▁world": 1002,
              "!": 1003,
              "▁caf": 1004,
              "▁": 13764
            },
            "merges": ["a b", "c d"]
          }
        }
    """.trimIndent()

    @Test
    fun `streaming loader skips normalizer and merges and decodes metaspace tokens`() {
        val tokenizer = CohereTokenizer.loadFromStream(
            ByteArrayInputStream(sampleTokenizerJson.toByteArray(StandardCharsets.UTF_8))
        )

        assertTrue(tokenizer.isSpecial(0))
        assertTrue(tokenizer.isSpecial(3))
        assertTrue(tokenizer.isSpecial(222))
        assertFalse(tokenizer.isSpecial(1000))

        // Special tokens skipped, leading space from '▁' stripped (Strip start=1, stop=0)
        val decoded = tokenizer.decode(intArrayOf(4, 222, 1000, 1001, 1002, 1003, 3), skipSpecialTokens = true)
        assertEquals("Hello, world!", decoded)
    }

    @Test
    fun `byte fallback fuses multi-byte utf8 sequences cleanly`() {
        val tokenizer = CohereTokenizer.loadFromStream(
            ByteArrayInputStream(sampleTokenizerJson.toByteArray(StandardCharsets.UTF_8))
        )

        // "▁caf" + <0xC3><0xA9> ('é') + "▁" + <0xE2><0x9C><0x93> ('✓')
        val decoded = tokenizer.decode(
            intArrayOf(1004, 450, 424, 13764, 481, 411, 402),
            skipSpecialTokens = true
        )
        assertEquals("café ✓", decoded)
    }

    @Test
    fun `skipSpecialTokens false preserves special token text`() {
        val tokenizer = CohereTokenizer.loadFromStream(
            ByteArrayInputStream(sampleTokenizerJson.toByteArray(StandardCharsets.UTF_8))
        )
        val decoded = tokenizer.decode(intArrayOf(1000, 3), skipSpecialTokens = false)
        assertEquals("Hello<|endoftext|>", decoded)
    }

    @Test
    fun `nospeech only decodes to empty string`() {
        val tokenizer = CohereTokenizer.loadFromStream(
            ByteArrayInputStream(sampleTokenizerJson.toByteArray(StandardCharsets.UTF_8))
        )
        assertEquals("", tokenizer.decode(intArrayOf(1, 3), skipSpecialTokens = true))
    }

    @Test
    fun `parseByteFallbackToken validates exact hex syntax`() {
        assertEquals(0x00, CohereTokenizer.parseByteFallbackToken("<0x00>"))
        assertEquals(0xFF, CohereTokenizer.parseByteFallbackToken("<0xFF>"))
        assertEquals(0xA9, CohereTokenizer.parseByteFallbackToken("<0xA9>"))
        assertEquals(-1, CohereTokenizer.parseByteFallbackToken("<0xGG>"))
        assertEquals(-1, CohereTokenizer.parseByteFallbackToken("<0x1>"))
        assertEquals(-1, CohereTokenizer.parseByteFallbackToken("hello"))
    }
}
