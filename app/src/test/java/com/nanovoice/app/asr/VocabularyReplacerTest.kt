package com.nanovoice.app.asr

import com.nanovoice.app.keyboard.dict.PersonalWordStat
import org.junit.Assert.assertEquals
import org.junit.Test

class VocabularyReplacerTest {

    @Test
    fun `built-in defaults fix common tech and personal ASR mishearings cleanly`() {
        val rules = VocabularyReplacer.DEFAULT_ENTRIES
        assertEquals(
            "Connect Tailscale and open Jellyfin for SyncPlay.",
            VocabularyReplacer.apply("Connect tail scale and open jelly fin for sync play.", rules)
        )
        assertEquals(
            "Running Antigravity on Rippling with Amrita using NanoVoice.",
            VocabularyReplacer.apply("Running anti gravity on rippling with amreeta using nano voice.", rules)
        )
        assertEquals(
            "Check Radarr, Sonarr, Prowlarr, Bitwarden, and GitHub on Mac mini.",
            VocabularyReplacer.apply("Check radarr, sonarr, prowlarr, bit warden, and git hub on mac mini.", rules)
        )
        assertEquals(
            "Send the UPI payment after verifying OTP.",
            VocabularyReplacer.apply("Send the upi payment after verifying otp.", rules)
        )
    }

    @Test
    fun `word-boundary safety prevents partial-word corruption`() {
        val rules = VocabularyReplacer.DEFAULT_ENTRIES + listOf(
            VocabReplacementEntry(spoken = "art", replacement = "ART")
        )

        // "upi" must NOT corrupt "stupid" or "cupid"
        assertEquals("That was stupid, cupid!", VocabularyReplacer.apply("That was stupid, cupid!", rules))
        // "otp" must NOT corrupt "footprint" or "hotspot"
        assertEquals("Check the hotspot footprint.", VocabularyReplacer.apply("Check the hotspot footprint.", rules))
        // "amrita" must NOT corrupt "amritanand"
        assertEquals("Meet amritanand today.", VocabularyReplacer.apply("Meet amritanand today.", rules))
        // "tail scale" must NOT corrupt "detail scaler"
        assertEquals("Check the detail scaler tool.", VocabularyReplacer.apply("Check the detail scaler tool.", rules))
        // "art" must NOT corrupt "start" or "party"
        assertEquals("Start the party with ART.", VocabularyReplacer.apply("Start the party with art.", rules))
    }

    @Test
    fun `handles punctuation, possessives, hyphens, and casing preservation`() {
        val rules = VocabularyReplacer.DEFAULT_ENTRIES + listOf(
            VocabReplacementEntry(spoken = "bhaiya", replacement = "bhaiyya")
        )

        // Possessive 's stays intact
        assertEquals("Ask Amrita's sister.", VocabularyReplacer.apply("Ask amreeta's sister.", rules))
        // Hyphenated spoken form matches multi-word rule
        assertEquals("Enable Tailscale and Antigravity!", VocabularyReplacer.apply("Enable tail-scale and anti-gravity!", rules))
        // Wrapped punctuation preserved
        assertEquals("(Jellyfin), [SyncPlay]!", VocabularyReplacer.apply("(jelly fin), [sync play]!", rules))
        // ALL CAPS input preserves ALL CAPS output
        assertEquals("USE TAILSCALE NOW", VocabularyReplacer.apply("USE TAIL SCALE NOW", rules))
        // Lowercase custom rule preserves Title Case and ALL CAPS from source
        assertEquals("Bhaiyaa -> Bhaiyya and BHAIYYA and bhaiyya", VocabularyReplacer.apply("Bhaiyaa -> Bhaiya and BHAIYA and bhaiya", rules))
    }

    @Test
    fun `longest phrase wins and user custom rule overrides built-in default`() {
        val rules = VocabularyReplacer.DEFAULT_ENTRIES + listOf(
            VocabReplacementEntry(id = 100, spoken = "nano voice keyboard", replacement = "NanoVoice IME", isDefault = false),
            VocabReplacementEntry(id = 101, spoken = "amrita", replacement = "Amrita S.", isDefault = false)
        )

        assertEquals(
            "Using NanoVoice IME and NanoVoice with Amrita S.",
            VocabularyReplacer.apply("Using nano voice keyboard and nano voice with amrita", rules)
        )
    }

    @Test
    fun `auto-boosts learned personal words via split-word join and phonetic near-match without touching base English`() {
        val now = 1_000_000L
        val personalWords = mapOf(
            "homelab" to PersonalWordStat(count = 5, lastUsedMs = now, explicitlyProtected = true),
            "bengaluru" to PersonalWordStat(count = 4, lastUsedMs = now, explicitlyProtected = true),
            "neekhar" to PersonalWordStat(count = 3, lastUsedMs = now, explicitlyProtected = true),
            "koramangala" to PersonalWordStat(count = 3, lastUsedMs = now, explicitlyProtected = false)
        )
        val baseDict = setOf(
            "my", "home", "lab", "in", "is", "near", "water", "table", "hello", "world", "great"
        )

        // 1. Split-word join: "Home lab" -> "Homelab" (preserving Title Case)
        assertEquals(
            "Homelab in Bengaluru is great.",
            VocabularyReplacer.apply(
                text = "Home lab in Bengalooru is great.",
                rules = emptyList(),
                personalWords = personalWords,
                isKnownBaseWord = { it in baseDict }
            )
        )

        // 2. Single-word 1-edit ASR misspelling -> learned personal word ("neekar" -> "neekhar")
        assertEquals(
            "Ask Neekhar near Koramangala.",
            VocabularyReplacer.apply(
                text = "Ask Neekar near Koramangla.",
                rules = emptyList(),
                personalWords = personalWords,
                isKnownBaseWord = { it in baseDict }
            )
        )

        // 3. Known base English words are NEVER hijacked by personal-LM fuzzy boosting
        val personalWithCloseWord = mapOf(
            "watar" to PersonalWordStat(count = 10, lastUsedMs = now, explicitlyProtected = true)
        )
        assertEquals(
            "Drink water at the table.",
            VocabularyReplacer.apply(
                text = "Drink water at the table.",
                rules = emptyList(),
                personalWords = personalWithCloseWord,
                isKnownBaseWord = { it in baseDict }
            )
        )
    }

    @Test
    fun `keyboard substitutions and vowel swaps cannot hijack an unfamiliar spoken word`() {
        val personal = listOf("pixet", "keybaord").associateWith {
            PersonalWordStat(12, 1L, explicitlyProtected = true)
        }
        val text = "Pixel keyboard."
        assertEquals(text, VocabularyReplacer.apply(text, emptyList(), personal))
        val rules = listOf(VocabReplacementEntry(spoken = "pixel", replacement = "Pixet"))
        assertEquals("Pixet keyboard.", VocabularyReplacer.apply(text, rules, personal))
    }
}
