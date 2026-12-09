package com.nanovoice.app.keyboard.dict

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.FileInputStream

class DictionaryAndAutocorrectTest {

    companion object {
        private lateinit var sharedEngine: DictionaryEngine

        private fun assetFile(name: String): File {
            val candidates = listOf(
                File("src/main/assets/$name"),
                File("app/src/main/assets/$name")
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Could not locate asset '$name' from ${File(".").absolutePath}")
        }

        @BeforeClass
        @JvmStatic
        fun setUpClass() {
            sharedEngine = createLoadedEngine(enableHinglish = true)
        }

        private fun createLoadedEngine(enableHinglish: Boolean = true): DictionaryEngine {
            val engine = DictionaryEngine()
            FileInputStream(assetFile("en_dict.txt.gz")).use { en ->
                FileInputStream(assetFile("hinglish_dict.txt.gz")).use { hi ->
                    engine.loadFromGzipStreams(en, hi, enableHinglish = enableHinglish)
                }
            }
            return engine
        }
    }

    @Test
    fun `autocorrects common English typos and contractions accurately`() {
        val cases = mapOf(
            "teh" to "the",
            "helo" to "hello",
            "thnaks" to "thanks",
            "recieve" to "receive",
            "tomorow" to "tomorrow",
            "tommorow" to "tomorrow",
            "becuase" to "because",
            "definately" to "definitely",
            "wrok" to "work",
            "keybaord" to "keyboard",
            "dont" to "don't",
            "cant" to "can't",
            "im" to "I'm",
            "i" to "I"
        )

        for ((typo, expected) in cases) {
            val sugg = sharedEngine.suggestForComposing(typo, autocorrectEnabled = true)
            assertEquals("Expected '$typo' -> '$expected', got $sugg", expected, sugg.center)
            assertTrue("Expected autoApplyCenter=true for '$typo'", sugg.autoApplyCenter)
            assertEquals("Left slot should preserve verbatim '$typo'", typo, sugg.left)
        }
    }

    @Test
    fun `preserves capitalization during autocorrection`() {
        val title = sharedEngine.suggestForComposing("Teh", autocorrectEnabled = true)
        assertEquals("The", title.center)

        val upper = sharedEngine.suggestForComposing("HELO", autocorrectEnabled = true)
        assertEquals("HELLO", upper.center)
    }

    @Test
    fun `does not overwrite valid English words`() {
        for (word in listOf("hello", "world", "work", "form", "android", "keyboard", "meeting")) {
            val sugg = sharedEngine.suggestForComposing(word, autocorrectEnabled = true)
            assertEquals(word, sugg.center)
            assertFalse("Valid word '$word' must not be auto-replaced", sugg.autoApplyCenter)
        }
    }

    @Test
    fun `built-in Hinglish vocabulary is recognized and never autocorrected`() {
        val hinglishWords = listOf(
            "bhai", "yaar", "nahi", "haan", "kya", "raha", "rahe", "abhi",
            "sahi", "bol", "maine", "tumko", "kuch", "bahut", "achha",
            "theek", "kal", "aaj", "ghar", "milte", "bhejo", "chalo"
        )
        for (word in hinglishWords) {
            assertTrue("Expected '$word' in Hinglish dictionary", sharedEngine.isKnownWord(word))
            val sugg = sharedEngine.suggestForComposing(word, autocorrectEnabled = true)
            assertEquals("Hinglish word '$word' must stay verbatim in center", word, sugg.center)
            assertFalse("Hinglish word '$word' must not auto-replace", sugg.autoApplyCenter)
        }

        // Hinglish conversational bigrams
        val afterKya = sharedEngine.suggestNextWords("kya")
        assertEquals("kar", afterKya.center)
        val afterTheek = sharedEngine.suggestNextWords("theek")
        assertEquals("hai", afterTheek.center)
    }

    @Test
    fun `learned personal words are strictly protected and never autocorrected`() {
        val engine = createLoadedEngine(enableHinglish = true)
        val customWord = "kuchbhi"
        val now = 1_700_000_000_000L

        // Learn the user's custom word (as happens whenever user commits it cleanly)
        engine.learnWord(customWord, previousWord = "bhai", nowMs = now)

        val sugg = engine.suggestForComposing(customWord, previousWord = "bhai", autocorrectEnabled = true, nowMs = now)
        assertEquals(customWord, sugg.center)
        assertFalse("Learned word '$customWord' must NEVER be autocorrected", sugg.autoApplyCenter)
        assertTrue(
            "Autocorrect candidates for learned word must be empty",
            engine.autocorrectCandidates(customWord, nowMs = now).isEmpty()
        )
    }

    @Test
    fun `bigram next-word predictions rank learned follow-ups with frequency and recency`() {
        val engine = createLoadedEngine(enableHinglish = true)
        val oldTs = 1_700_000_000_000L
        val recentTs = oldTs + 30L * 86_400_000L // 30 days later

        // Old follow-up typed twice 30 days ago
        engine.learnWord("meeting", previousWord = "kal", nowMs = oldTs)
        engine.learnWord("meeting", previousWord = "kal", nowMs = oldTs)

        // Newer follow-up typed twice recently -> recency boost must put it #1 in center!
        engine.learnWord("projector", previousWord = "kal", nowMs = recentTs)
        engine.learnWord("projector", previousWord = "kal", nowMs = recentTs)

        val next = engine.suggestNextWords("kal", capitalize = false, nowMs = recentTs)
        assertEquals("Recent learned bigram should rank #1 in center slot", "projector", next.center)
        assertEquals("Older learned bigram should rank #2 in left slot", "meeting", next.left)
    }

    @Test
    fun `backspace-undo protects original word from all future autocorrections`() {
        val engine = createLoadedEngine(enableHinglish = true)
        val now = 1_700_000_000_000L

        // Initially, "dont" autocorrects to "don't" and "miltay" autocorrects to a close word
        val beforeShortcut = engine.suggestForComposing("dont", autocorrectEnabled = true, nowMs = now)
        assertEquals("don't", beforeShortcut.center)
        assertTrue(beforeShortcut.autoApplyCenter)

        val beforeTypo = engine.suggestForComposing("miltay", autocorrectEnabled = true, nowMs = now)
        assertTrue("Expected non-dictionary 'miltay' to offer autocorrection initially", beforeTypo.center != "miltay")

        // User hits Backspace immediately after autocorrection -> protectWordFromAutocorrect is called!
        engine.protectWordFromAutocorrect("dont", nowMs = now)
        engine.protectWordFromAutocorrect("miltay", nowMs = now)

        // Subsequent typing MUST preserve both verbatim without auto-applying any replacement!
        val afterShortcut = engine.suggestForComposing("dont", autocorrectEnabled = true, nowMs = now + 1000L)
        assertEquals("dont", afterShortcut.center)
        assertFalse(afterShortcut.autoApplyCenter)

        val afterTypo = engine.suggestForComposing("miltay", autocorrectEnabled = true, nowMs = now + 1000L)
        assertEquals("miltay", afterTypo.center)
        assertFalse(afterTypo.autoApplyCenter)
    }

    @Test
    fun `autocorrects real-world fat-finger and transposition typos from live test`() {
        val cases = mapOf(
            "dk" to "do",
            "yku" to "you",
            "onyl" to "only",
            "lartyl" to "partly",
            "ibyl" to "only",
            "teh" to "the"
        )
        for ((typo, expected) in cases) {
            val sugg = sharedEngine.suggestForComposing(typo, autocorrectEnabled = true)
            assertEquals("Expected '$typo' -> '$expected', got $sugg", expected, sugg.center)
            assertTrue("Expected autoApplyCenter=true for '$typo'", sugg.autoApplyCenter)
            assertEquals("Left slot should preserve verbatim '$typo'", typo, sugg.left)
        }
    }

    @Test
    fun `listPersonalWords returns usage counts and supports single-word deletion`() {
        val engine = createLoadedEngine(enableHinglish = true)
        val now = 1_700_000_000_000L
        engine.learnWord("bhaijaan", nowMs = now)
        engine.learnWord("bhaijaan", nowMs = now + 1000L)
        engine.learnWord("dk", nowMs = now + 2000L)

        val listed = engine.listPersonalWords()
        assertEquals(2, listed.size)
        assertEquals("bhaijaan", listed[0].first)
        assertEquals(2, listed[0].second.count)
        assertEquals("dk", listed[1].first)

        // Delete accidental typo "dk" -> no longer protected, autocorrects to "do" again!
        engine.forgetWord("dk")
        assertEquals(1, engine.listPersonalWords().size)
        assertEquals("do", engine.suggestForComposing("dk", autocorrectEnabled = true).center)
    }

    @Test
    fun `forgetWord removes learned word from predictions and bigrams`() {
        val engine = createLoadedEngine(enableHinglish = true)
        val now = 1_700_000_000_000L

        engine.learnWord("typowordx", previousWord = "hello", nowMs = now)
        assertEquals("typowordx", engine.suggestNextWords("hello", nowMs = now).center)
        assertTrue(engine.prefixCompletions("typow", nowMs = now).contains("typowordx"))

        // User long-presses chip to forget
        engine.forgetWord("typowordx")
        assertFalse(engine.isPersonalWord("typowordx"))
        assertFalse(engine.prefixCompletions("typow", nowMs = now).contains("typowordx"))
        assertFalse(engine.suggestNextWords("hello", nowMs = now).center == "typowordx")
    }
}
