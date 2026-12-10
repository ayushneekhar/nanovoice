package com.nanovoice.app.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutocorrectHistoryTest {

    @Test
    fun `finds earlier autocorrected word after typing many more words in a sentence`() {
        val history = AutocorrectHistory()

        // Sentence: "I think [bot->not] is working really well today in this app"
        history.record(
            originalWord = "bot",
            committedWord = "not",
            previousWord = "think",
            approxStartOffset = 8,
            timestampMs = 1_000L
        )
        // Later autocorrections in the same sentence
        history.record(
            originalWord = "wrking",
            committedWord = "working",
            previousWord = "is",
            approxStartOffset = 15,
            timestampMs = 2_000L
        )
        history.record(
            originalWord = "tdoay",
            committedWord = "today",
            previousWord = "well",
            approxStartOffset = 35,
            timestampMs = 3_000L
        )

        // User moves cursor back to word #3 ("not" at offset 8, preceded by "think")
        val match = history.findMatch(
            currentWord = "not",
            previousWord = "think",
            wordStartOffset = 8
        )
        assertNotNull(match)
        assertEquals("bot", match!!.originalWord)
        assertEquals("not", match.committedWord)
    }

    @Test
    fun `disambiguates duplicate occurrences and tolerates minor offset shifts from earlier edits`() {
        val history = AutocorrectHistory()

        // Word #3: "bot" -> "not" at offset 8 after "think"
        history.record(
            originalWord = "bot",
            committedWord = "not",
            previousWord = "think",
            approxStartOffset = 8,
            timestampMs = 1_000L
        )

        // Unrelated genuine "not" at offset 48 after "do" should NOT falsely surface "bot"
        val unrelated = history.findMatch(
            currentWord = "not",
            previousWord = "do",
            wordStartOffset = 48
        )
        assertNull(unrelated)

        // User inserted "Actually " at start of sentence, shifting word #3 from 8 -> 17 while prevWord stays "think"
        val shifted = history.findMatch(
            currentWord = "not",
            previousWord = "think",
            wordStartOffset = 17
        )
        assertNotNull(shifted)
        assertEquals("bot", shifted!!.originalWord)

        // User edited previous word ("think" -> "believe") while keeping offset within +/-12 chars
        val prevChanged = history.findMatch(
            currentWord = "not",
            previousWord = "believe",
            wordStartOffset = 10
        )
        assertNotNull(prevChanged)
        assertEquals("bot", prevChanged!!.originalWord)
    }

    @Test
    fun `enforces bounded capacity and clears on field change`() {
        val history = AutocorrectHistory(maxEntries = 3)
        history.record("w1", "c1", previousWord = null, approxStartOffset = 0, timestampMs = 1L)
        history.record("w2", "c2", previousWord = "c1", approxStartOffset = 3, timestampMs = 2L)
        history.record("w3", "c3", previousWord = "c2", approxStartOffset = 6, timestampMs = 3L)
        history.record("w4", "c4", previousWord = "c3", approxStartOffset = 9, timestampMs = 4L)

        assertEquals(3, history.size)
        assertNull("Oldest record should have been evicted", history.findMatch("c1", null, 0))
        assertEquals("w2", history.findMatch("c2", "c1", 3)?.originalWord)
        assertEquals("w4", history.findMatch("c4", "c3", 9)?.originalWord)

        history.suppressWordInSession("w4")
        assertTrue(history.isSuppressedInSession("w4"))
        assertTrue(history.isSuppressedInSession("W4"))

        // Field change / onFinishInput clears both history and session suppression
        history.clear()
        assertEquals(0, history.size)
        assertNull(history.findMatch("c4", "c3", 9))
        assertFalse(history.isSuppressedInSession("w4"))
    }

    @Test
    fun `reverting an earlier word removes record and suppresses re-autocorrect in session`() {
        val history = AutocorrectHistory()
        history.record("bot", "not", previousWord = "my", approxStartOffset = 3)

        val match = history.findMatch("not", previousWord = "my", wordStartOffset = 3)
        assertNotNull(match)

        // Simulate tapping the revert chip in the prediction bar
        history.remove(match!!)
        history.suppressWordInSession(match.originalWord)

        assertNull(history.findMatch("not", previousWord = "my", wordStartOffset = 3))
        assertTrue(history.isSuppressedInSession("bot"))
    }
}
