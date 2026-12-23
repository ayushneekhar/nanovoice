package com.nanovoice.app.keyboard.dict

import com.nanovoice.app.keyboard.touch.AdaptiveTouchCalibrator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.FileInputStream

class SlangAllowlistAndRevertTest {

    companion object {
        private fun assetFile(name: String): File =
            listOf(File("src/main/assets/$name"), File("app/src/main/assets/$name")).firstOrNull { it.isFile }
                ?: error("Could not locate asset '$name' from ${File(".").absolutePath}")

        private fun newEngine(): DictionaryEngine {
            val engine = DictionaryEngine()
            FileInputStream(assetFile("en_dict.txt")).use { en ->
                FileInputStream(assetFile("hinglish_dict.txt")).use { hi ->
                    engine.loadFromAutoStreams(en, hi, enableHinglish = true)
                }
            }
            return engine
        }

        private lateinit var shared: DictionaryEngine

        @BeforeClass
        @JvmStatic
        fun setUpClass() {
            shared = newEngine()
        }
    }

    @Test
    fun `slang from the user's reverts is never auto-replaced`() {
        // Each of these was autocorrected and reverted in the export (nah->nau, obv->bob, ...)
        val tokens = listOf("nah", "obv", "wdym", "gta", "org", "jus", "wats", "gon", "cuz", "golu", "omgg", "bruh", "ofc", "fwiw")
        for (t in tokens) {
            val s = shared.suggestForComposing(t, autocorrectEnabled = true)
            assertFalse("'$t' must not auto-apply, got $s", s.autoApplyCenter)
            assertEquals(t, s.center.lowercase())
            assertTrue(shared.autocorrectCandidates(t).isEmpty())
        }
        // Casing of a sentence-initial token is preserved
        assertEquals("Nah", shared.suggestForComposing("Nah", autocorrectEnabled = true).center)
    }

    @Test
    fun `allowlist does not stop real typos from being fixed`() {
        val s = shared.suggestForComposing("teh", autocorrectEnabled = true)
        assertEquals("the", s.center)
        assertTrue(s.autoApplyCenter)
    }

    @Test
    fun `a blocked allowlist word is no longer protected`() {
        val engine = newEngine()
        assertFalse(engine.suggestForComposing("gon", autocorrectEnabled = true).autoApplyCenter)
        engine.forgetWord("gon")
        assertTrue(engine.isBlocked("gon"))
        assertTrue(engine.autocorrectCandidates("gon").isNotEmpty())
    }

    @Test
    fun `a single revert protects the raw token from then on`() {
        val engine = newEngine()
        val now = 1_800_000_000_000L
        for (raw in listOf("lefa", "kabad", "sneek")) {
            val before = engine.suggestForComposing(raw, autocorrectEnabled = true, nowMs = now)
            assertTrue("'$raw' is autocorrected before the revert, got $before", before.autoApplyCenter)

            // Backspace right after the autocorrection -> NanoVoiceImeService calls this once
            engine.protectWordFromAutocorrect(raw, nowMs = now)

            val after = engine.suggestForComposing(raw, autocorrectEnabled = true, nowMs = now + 60_000L)
            assertEquals(raw, after.center)
            assertFalse(after.autoApplyCenter)
            assertTrue(engine.autocorrectCandidates(raw, nowMs = now + 60_000L).isEmpty())
        }
    }

    @Test
    fun `personal confusion costs lower edit distance for the user's frequent mistaps only`() {
        val cal = AdaptiveTouchCalibrator()
        val base = DictionaryEngine.editDistanceScore("iver", "over")
        val personal = DictionaryEngine.editDistanceScore("iver", "over", cal)
        assertTrue("i->o is one of the most common mistaps", personal < base)
        // A pair never seen as a confusion keeps its base cost
        assertEquals(
            DictionaryEngine.editDistanceScore("qat", "wat"),
            DictionaryEngine.editDistanceScore("qat", "wat", cal),
            0f
        )
        cal.enabled = false
        assertEquals(base, DictionaryEngine.editDistanceScore("iver", "over", cal), 0f)
    }

    @Test
    fun `personal costs do not change which known words get autocorrected`() {
        val engine = newEngine()
        val words = listOf("hello", "there", "going", "work", "think", "phone", "look", "kids", "pool")
        val baseline = words.map { engine.suggestForComposing(it, autocorrectEnabled = true) }
        engine.spatialCostProvider = AdaptiveTouchCalibrator()
        val withPersonal = words.map { engine.suggestForComposing(it, autocorrectEnabled = true) }
        for (i in words.indices) {
            assertEquals(words[i], baseline[i].autoApplyCenter, withPersonal[i].autoApplyCenter)
        }
    }
}
