package com.nanovoice.app.ime

import com.nanovoice.app.keyboard.dict.DictionaryEngine
import com.nanovoice.app.keyboard.dict.DictionaryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordComposerTest {

    private fun testDictionary(): DictionaryEngine = DictionaryEngine().apply {
        loadFromEntries(
            english = listOf(
                DictionaryEntry("the", 900_000),
                DictionaryEntry("not", 700_000),
                DictionaryEntry("develop", 400_000),
                DictionaryEntry("development", 550_000),
                DictionaryEntry("developer", 300_000),
                DictionaryEntry("developing", 280_000),
                DictionaryEntry("don't", 500_000),
                DictionaryEntry("bot", 5_000)
            ),
            enableHinglish = false
        )
    }

    @Test
    fun `re-composes existing word at cursor end so develop + ment suggests development`() {
        val dict = testDictionary()
        val sentence = "I want to develop more"
        // Cursor moved to end of "develop" (index 17)
        val cursor = "I want to develop".length
        val before = sentence.substring(0, cursor)
        val after = sentence.substring(cursor)

        val boundary = WordComposer.findWordAtCursor(before, after, cursorPos = cursor)
        assertNotNull(boundary)
        assertEquals("develop", boundary!!.fullWord)
        assertEquals("develop", boundary.beforeWord)
        assertEquals("", boundary.afterWord)
        assertEquals(7, boundary.cursorOffsetInWord)
        assertEquals(10, boundary.wordStartOffset)
        assertEquals(17, boundary.wordEndOffset)

        val composer = WordComposer()
        composer.attachExisting(boundary, attachedToIc = true)
        assertFalse(composer.modifiedSinceAttach)
        assertTrue(composer.isCursorAtEnd)

        // Typing 'm' extends "develop" -> "developm" and immediately surfaces "development" in suggestions
        composer.insertAtCursor("m")
        assertEquals("developm", composer.word)
        assertEquals(8, composer.cursorOffset)
        assertTrue(composer.modifiedSinceAttach)

        val afterM = dict.suggestForComposing(composer.word, previousWord = "to", autocorrectEnabled = true)
        assertTrue(
            "Expected 'development' in prediction bar after typing 'm' onto 'develop', got $afterM",
            "development" in listOf(afterM.left, afterM.center, afterM.right)
        )

        composer.insertAtCursor("e")
        assertEquals("developme", composer.word)
        val afterMe = dict.suggestForComposing(composer.word, previousWord = "to", autocorrectEnabled = true)
        assertTrue(
            "Expected 'development' in prediction bar for 'developme', got $afterMe",
            "development" in listOf(afterMe.left, afterMe.center, afterMe.right)
        )

        composer.insertAtCursor("n")
        assertEquals("developmen", composer.word)
        val afterMen = dict.suggestForComposing(composer.word, previousWord = "to", autocorrectEnabled = true)
        assertEquals("development", afterMen.center)

        composer.insertAtCursor("t")
        assertEquals("development", composer.word)
        val afterMent = dict.suggestForComposing(composer.word, previousWord = "to", autocorrectEnabled = true)
        assertEquals("development", afterMent.center)
        assertEquals(11, composer.cursorOffset)
        assertEquals(10, composer.wordStartOffset)
        assertEquals(21, composer.wordEndOffset)
    }

    @Test
    fun `handles mid-word boundary detection, insertion, and backspace without corrupting text`() {
        val sentence = "I want to devlop more"
        // Cursor placed between 'v' and 'l' in "devlop"
        val cursor = "I want to dev".length
        val before = sentence.substring(0, cursor)
        val after = sentence.substring(cursor)

        val boundary = WordComposer.findWordAtCursor(before, after, cursorPos = cursor)
        assertNotNull(boundary)
        assertEquals("devlop", boundary!!.fullWord)
        assertEquals("dev", boundary.beforeWord)
        assertEquals("lop", boundary.afterWord)
        assertEquals(3, boundary.cursorOffsetInWord)
        assertEquals(10, boundary.wordStartOffset)
        assertEquals(16, boundary.wordEndOffset)

        val composer = WordComposer()
        composer.attachExisting(boundary, attachedToIc = true)
        assertTrue(composer.isCursorMidWord)
        assertEquals(3, composer.charsBeforeCursor)
        assertEquals(3, composer.charsAfterCursor)

        // Insert 'e' in the middle -> "deve|lop"
        composer.insertAtCursor("e")
        assertEquals("develop", composer.word)
        assertEquals(4, composer.cursorOffset)
        assertEquals(3, composer.charsAfterCursor)
        assertTrue(composer.isCursorMidWord)

        // Backspace in the middle -> "dev|lop"
        assertTrue(composer.deleteCharBeforeCursor())
        assertEquals("devlop", composer.word)
        assertEquals(3, composer.cursorOffset)
        assertEquals(3, composer.charsAfterCursor)
    }

    @Test
    fun `ignores cursor after whitespace, at word start, after closing quotes, and on digit-attached tokens`() {
        // After space
        assertNull(WordComposer.findWordAtCursor("I want to ", "develop more", cursorPos = 10))
        // Immediately at start of a word (preceded by space -> user wants to insert before word)
        assertNull(WordComposer.findWordAtCursor("hello ", "world", cursorPos = 6))
        // Empty before cursor
        assertNull(WordComposer.findWordAtCursor("", "develop", cursorPos = 0))
        // After punctuation
        assertNull(WordComposer.findWordAtCursor("hello.", " world", cursorPos = 6))
        // After closing single quote
        assertNull(WordComposer.findWordAtCursor("said 'hello'", " today", cursorPos = 12))
        // Digit-attached token
        assertNull(WordComposer.findWordAtCursor("use v2beta", " now", cursorPos = 10))
        assertNull(WordComposer.findWordAtCursor("item dev", "123", cursorPos = 8))

        // Opening single quote before word STILL detects the word cleanly without the quote
        val quoted = WordComposer.findWordAtCursor("said 'develop", " more", cursorPos = 13)
        assertNotNull(quoted)
        assertEquals("develop", quoted!!.fullWord)
        assertEquals(6, quoted.wordStartOffset)
        assertEquals(13, quoted.wordEndOffset)

        // Contraction mid-word ("don'|t") and typing after apostrophe ("don'|" + 't')
        val midContraction = WordComposer.findWordAtCursor("I don'", "t know", cursorPos = 6)
        assertNotNull(midContraction)
        assertEquals("don't", midContraction!!.fullWord)
        assertEquals(4, midContraction.cursorOffsetInWord)

        val typingContraction = WordComposer.findWordAtCursor(
            "I don'",
            " know",
            cursorPos = 6,
            includeTrailingApostrophe = true
        )
        assertNotNull(typingContraction)
        assertEquals("don'", typingContraction!!.fullWord)
    }

    @Test
    fun `untouched re-attached word does not auto-replace on space until edited`() {
        val boundary = WordComposer.findWordAtCursor("I typed teh", " here", cursorPos = 11)!!
        val composer = WordComposer()
        composer.attachExisting(boundary, attachedToIc = true)

        assertFalse(
            "Untouched re-attached word should not auto-apply autocorrect on Space",
            composer.shouldAutoApplyAutocorrect(
                allowAutocorrect = true,
                autocorrectEnabled = true,
                candidateAutoApply = true,
                candidateWord = "the",
                sessionSuppressed = false
            )
        )

        // Once the user edits the word, normal autocorrect resumes
        composer.deleteCharBeforeCursor()
        composer.insertAtCursor("h")
        assertTrue(
            composer.shouldAutoApplyAutocorrect(
                allowAutocorrect = true,
                autocorrectEnabled = true,
                candidateAutoApply = true,
                candidateWord = "the",
                sessionSuppressed = false
            )
        )
    }

    @Test
    fun `undo autocorrect via backspace followed by space keeps original word without re-autocorrecting`() {
        val dict = testDictionary()
        val history = AutocorrectHistory()
        val composer = WordComposer()

        // 1. User types "teh" and presses Space -> autocorrects to "the"
        composer.startNewWord("teh", startOffset = 0)
        val firstSuggestions = dict.suggestForComposing(composer.word, autocorrectEnabled = true)
        assertEquals("the", firstSuggestions.center)
        assertTrue(firstSuggestions.autoApplyCenter)
        assertTrue(
            composer.shouldAutoApplyAutocorrect(
                allowAutocorrect = true,
                autocorrectEnabled = true,
                candidateAutoApply = firstSuggestions.autoApplyCenter,
                candidateWord = firstSuggestions.center,
                sessionSuppressed = history.isSuppressedInSession(composer.word)
            )
        )
        history.record(originalWord = "teh", committedWord = "the", previousWord = null, approxStartOffset = 0)
        composer.clear()

        // 2. User presses Backspace immediately -> reverts back to "teh" with autocorrect suppressed
        history.removeMostRecent("teh", "the")
        history.suppressWordInSession("teh")
        composer.startNewWord("teh", startOffset = 0, autocorrectSuppressed = true)

        // 3. User presses Space immediately afterward -> MUST keep "teh" verbatim (no re-autocorrect!)
        val afterUndoSuggestions = dict.suggestForComposing(
            rawInput = composer.word,
            autocorrectEnabled = !composer.autocorrectSuppressed && !history.isSuppressedInSession(composer.word)
        )
        assertFalse(afterUndoSuggestions.autoApplyCenter)
        assertFalse(
            "Pressing Space right after Backspace undo must NOT re-autocorrect",
            composer.shouldAutoApplyAutocorrect(
                allowAutocorrect = true,
                autocorrectEnabled = true,
                candidateAutoApply = true,
                candidateWord = "the",
                sessionSuppressed = history.isSuppressedInSession(composer.word)
            )
        )

        // 4. After committing Space and starting a new word, per-word suppression is cleared
        composer.clear()
        assertFalse(composer.autocorrectSuppressed)

        // 5. Further editing a suppressed word also resets per-word suppression
        composer.startNewWord("teh", startOffset = 0, autocorrectSuppressed = true)
        assertTrue(composer.autocorrectSuppressed)
        composer.insertAtCursor("e")
        assertFalse(composer.autocorrectSuppressed)
        assertEquals("tehe", composer.word)
    }
}
