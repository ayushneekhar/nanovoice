package com.nanovoice.app.ime.panels

import com.nanovoice.app.keyboard.dict.DictionaryEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.FileInputStream

class EmojiCatalogAndRecommendationTest {

    companion object {
        private lateinit var engine: DictionaryEngine

        private fun assetFile(name: String): File {
            val candidates = listOf(
                File("src/main/assets/$name"),
                File("app/src/main/assets/$name")
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Could not locate asset '$name'")
        }

        @BeforeClass
        @JvmStatic
        fun setUpClass() {
            engine = DictionaryEngine()
            FileInputStream(assetFile("en_dict.txt")).use { en ->
                FileInputStream(assetFile("hinglish_dict.txt")).use { hi ->
                    engine.loadFromAutoStreams(en, hi, enableHinglish = true)
                }
            }
        }
    }

    @Test
    fun `emoji search matches exact names, shortcodes, synonyms, prefixes, and Hinglish keywords`() {
        val expectedTopMatches = mapOf(
            "cry" to "😭",
            "sob" to "😭",
            "skull" to "💀",
            "dead" to "💀",
            "fire" to "🔥",
            "lit" to "🔥",
            "laugh" to "😂",
            "lol" to "😂",
            "lmao" to "😂",
            "heart" to "❤️",
            "love" to "❤️",
            "cat" to "🐱",
            "dog" to "🐶",
            "check" to "✅",
            "pray" to "🙏",
            "thanks" to "🙏",
            "eyes" to "👀",
            "pizza" to "🍕",
            "coffee" to "☕",
            "chai" to "🍵",
            "sleep" to "😴",
            "angry" to "😡",
            "cool" to "😎",
            "clap" to "👏",
            "100" to "💯",
            // Hinglish search terms
            "pyar" to "❤️",
            "gussa" to "😡",
            "khush" to "😊",
            "barish" to "🌧️",
            "paisa" to "💰",
            "namaste" to "🙏"
        )

        for ((query, expectedEmoji) in expectedTopMatches) {
            val results = EmojiCatalog.search(query)
            assertTrue(
                "Expected '$expectedEmoji' in search results for '$query', got $results",
                results.contains(expectedEmoji)
            )
            assertEquals(
                "Expected '$expectedEmoji' ranked #1 for '$query', got $results",
                expectedEmoji,
                results.firstOrNull()
            )
        }

        // Prefix & case-insensitive queries
        assertTrue(EmojiCatalog.search("PIZZ").contains("🍕"))
        assertTrue(EmojiCatalog.search("coff").contains("☕"))
        assertTrue(EmojiCatalog.search("rock").contains("🚀"))
        assertTrue(EmojiCatalog.search("  Fire  ").firstOrNull() == "🔥")

        // Empty or nonsense query returns empty list cleanly
        assertTrue(EmojiCatalog.search("").isEmpty())
        assertTrue(EmojiCatalog.search("   ").isEmpty())
        assertTrue(EmojiCatalog.search("zzqqxxww").isEmpty())
    }

    @Test
    fun `contextual word recommendations match strong chat words and stay quiet on neutral words`() {
        val strongWords = mapOf(
            "fire" to "🔥",
            "cry" to "😭",
            "lol" to "😂",
            "love" to "❤️",
            "heart" to "❤️",
            "ok" to "👌",
            "thanks" to "🙏",
            "sad" to "😢",
            "happy" to "😊",
            "party" to "🥳",
            "skull" to "💀",
            "cat" to "🐱",
            "dog" to "🐶",
            "pizza" to "🍕",
            "coffee" to "☕",
            "sleep" to "😴",
            "angry" to "😡",
            "cool" to "😎",
            "clap" to "👏",
            "eyes" to "👀",
            "100" to "💯",
            "bhai" to "🤝",
            "Fire!" to "🔥"
        )
        for ((word, expected) in strongWords) {
            assertEquals("Expected '$word' -> '$expected'", expected, EmojiCatalog.recommendForWord(word))
        }

        // Neutral/grammar words should NOT trigger noisy emoji pills
        for (neutral in listOf("the", "is", "and", "from", "with", "that", "accounts", "couple", "other")) {
            assertNull("Expected no emoji pill for neutral word '$neutral'", EmojiCatalog.recommendForWord(neutral))
        }
    }

    @Test
    fun `top suggestion bar includes contextual emoji pill without displacing autocorrect or predictions`() {
        // 1. Typing an exact keyword surfaces emoji pill alongside intact text slots
        val fireSugg = engine.suggestForComposing("fire", autocorrectEnabled = true)
        assertEquals("fire", fireSugg.center)
        assertFalse(fireSugg.autoApplyCenter)
        assertEquals("🔥", fireSugg.emojiSuggestion)

        // 2. Typing a typo ("thnaks" -> "thanks") preserves autocorrect in center + verbatim in left AND shows 🙏 pill!
        val typoSugg = engine.suggestForComposing("thnaks", autocorrectEnabled = true)
        assertEquals("thnaks", typoSugg.left)
        assertEquals("thanks", typoSugg.center)
        assertTrue(typoSugg.autoApplyCenter)
        assertEquals("🙏", typoSugg.emojiSuggestion)

        // 3. After committing a word (composing empty), previousWord triggers contextual emoji pill alongside next-word predictions
        val afterThanks = engine.suggestNextWords("thanks")
        assertTrue(afterThanks.center.isNotEmpty())
        assertEquals("🙏", afterThanks.emojiSuggestion)

        val afterFire = engine.suggestNextWords("fire")
        assertTrue(afterFire.center.isNotEmpty())
        assertEquals("🔥", afterFire.emojiSuggestion)

        // 4. Neutral word produces empty emojiSuggestion
        val afterThe = engine.suggestNextWords("the")
        assertEquals("", afterThe.emojiSuggestion)
    }
}
