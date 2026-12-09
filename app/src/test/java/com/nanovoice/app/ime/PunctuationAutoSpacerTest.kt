package com.nanovoice.app.ime

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PunctuationAutoSpacerTest {

    /**
     * Minimal editor harness simulating sequential keystrokes against [PunctuationAutoSpacer].
     */
    private class SimulatedEditor(
        initialText: String = "",
        var autoSpaceEnabled: Boolean = true,
        var fieldEligible: Boolean = true
    ) {
        val spacer = PunctuationAutoSpacer()
        val buffer = StringBuilder(initialText)

        fun typeWord(word: String) {
            spacer.reset()
            buffer.append(word)
        }

        fun tapSuggestion(word: String) {
            buffer.append(word).append(' ')
            spacer.markWordAutoSpace()
        }

        fun typeNonWord(
            text: String,
            hasComposing: Boolean = false,
            textAfterCursor: String = ""
        ) {
            val action = spacer.onNonWordKey(
                text = text,
                textBeforeCursor = buffer.toString(),
                hasComposing = hasComposing,
                autoSpaceEnabled = autoSpaceEnabled,
                fieldEligible = fieldEligible,
                textAfterCursor = textAfterCursor
            )
            if (action.deleteCharsBeforeCursor > 0) {
                buffer.delete(buffer.length - action.deleteCharsBeforeCursor, buffer.length)
            }
            buffer.append(action.textToCommit)
        }

        fun tapSpace() {
            val spaceAction = spacer.onManualSpace(buffer.toString())
            if (!spaceAction.consumeWithoutInserting) {
                buffer.append(' ')
            }
        }

        val text: String get() = buffer.toString()
    }

    @Test
    fun `auto-inserts trailing space after period, comma, exclamation, question, semicolon, and colon`() {
        val cases = listOf(
            "done" to "." to "done. ",
            "hello" to "," to "hello, ",
            "nice" to "!" to "nice! ",
            "really" to "?" to "really? ",
            "first" to ";" to "first; ",
            "note" to ":" to "note: "
        )
        for ((input, expected) in cases) {
            val (word, punct) = input
            val editor = SimulatedEditor(word)
            editor.typeNonWord(punct, hasComposing = true)
            assertEquals("Failed for '$word' + '$punct'", expected, editor.text)
            assertEquals(PunctuationAutoSpacer.AutoSpaceState.PUNCTUATION, editor.spacer.state)
        }
    }

    @Test
    fun `manual space tap immediately after punctuation auto-space is deduplicated once`() {
        val editor = SimulatedEditor("hello")
        editor.typeNonWord(",", hasComposing = true)
        assertEquals("hello, ", editor.text)

        // First manual space consumes the auto-space flag without inserting a duplicate space
        editor.tapSpace()
        assertEquals("hello, ", editor.text)
        assertEquals(PunctuationAutoSpacer.AutoSpaceState.NONE, editor.spacer.state)

        // Second manual space inserts normally
        editor.tapSpace()
        assertEquals("hello,  ", editor.text)
    }

    @Test
    fun `punctuation after word auto-space swaps before the space`() {
        val editor = SimulatedEditor()
        editor.tapSuggestion("hello")
        assertEquals("hello ", editor.text)

        editor.typeNonWord(",")
        assertEquals("hello, ", editor.text)
        assertEquals(PunctuationAutoSpacer.AutoSpaceState.PUNCTUATION, editor.spacer.state)

        // With auto-space disabled, still pulls punctuation before the word auto-space without adding a new one
        val editorDisabled = SimulatedEditor(autoSpaceEnabled = false)
        editorDisabled.tapSuggestion("hello")
        editorDisabled.typeNonWord(",")
        assertEquals("hello,", editorDisabled.text)
        assertEquals(PunctuationAutoSpacer.AutoSpaceState.NONE, editorDisabled.spacer.state)
    }

    @Test
    fun `opening quote after word auto-space does not strip space`() {
        val editor = SimulatedEditor()
        editor.tapSuggestion("said")
        editor.typeNonWord("\"")
        assertEquals("said \"", editor.text)
    }

    @Test
    fun `chained punctuation, ellipsis, and closing quotes strip preceding auto-space`() {
        // Ellipsis: ...
        val ellipsis = SimulatedEditor("wait")
        ellipsis.typeNonWord(".", hasComposing = true)
        ellipsis.typeNonWord(".")
        ellipsis.typeNonWord(".")
        assertEquals("wait... ", ellipsis.text)
        ellipsis.typeWord("what")
        assertEquals("wait... what", ellipsis.text)

        // Interrobang: ?!
        val interrobang = SimulatedEditor("what")
        interrobang.typeNonWord("?", hasComposing = true)
        interrobang.typeNonWord("!")
        assertEquals("what?! ", interrobang.text)

        // Double exclamation: !!
        val doubleBang = SimulatedEditor("nice")
        doubleBang.typeNonWord("!", hasComposing = true)
        doubleBang.typeNonWord("!")
        assertEquals("nice!! ", doubleBang.text)

        // Closing brackets & quotes: .), .], .}, .", .'
        for (closer in listOf(")", "]", "}", "\"", "'")) {
            val e = SimulatedEditor("done")
            e.typeNonWord(".", hasComposing = true)
            assertEquals("done. ", e.text)
            e.typeNonWord(closer)
            assertEquals("Failed for closer '$closer'", "done.$closer", e.text)
            assertEquals(PunctuationAutoSpacer.AutoSpaceState.NONE, e.spacer.state)
        }
    }

    @Test
    fun `preserves decimals, thousands separators, and time colons after digits`() {
        // 3.14
        val decimal = SimulatedEditor("3")
        decimal.typeNonWord(".")
        decimal.typeNonWord("1")
        decimal.typeNonWord("4")
        assertEquals("3.14", decimal.text)

        // 1,000
        val thousands = SimulatedEditor("1")
        thousands.typeNonWord(",")
        thousands.typeNonWord("0")
        thousands.typeNonWord("0")
        thousands.typeNonWord("0")
        assertEquals("1,000", thousands.text)

        // 12:30
        val time = SimulatedEditor("12")
        time.typeNonWord(":")
        time.typeNonWord("3")
        time.typeNonWord("0")
        assertEquals("12:30", time.text)

        // Exclamation and question mark after digits STILL auto-space
        val bang = SimulatedEditor("100")
        bang.typeNonWord("!")
        assertEquals("100! ", bang.text)

        val question = SimulatedEditor("5")
        question.typeNonWord("?")
        assertEquals("5? ", question.text)
    }

    @Test
    fun `suppresses auto-space inside URL, domain, and email tokens`() {
        // https://example.com
        val httpsUrl = SimulatedEditor("https")
        httpsUrl.typeNonWord(":", hasComposing = true)
        httpsUrl.typeNonWord("/")
        httpsUrl.typeNonWord("/")
        httpsUrl.typeWord("example")
        httpsUrl.typeNonWord(".", hasComposing = true)
        httpsUrl.typeWord("com")
        assertEquals("https://example.com", httpsUrl.text)

        // http://foo.bar
        val httpUrl = SimulatedEditor("http://foo")
        httpUrl.typeNonWord(".", hasComposing = true)
        httpUrl.typeWord("bar")
        assertEquals("http://foo.bar", httpUrl.text)

        // www.google.com
        val wwwDomain = SimulatedEditor("www")
        wwwDomain.typeNonWord(".", hasComposing = true)
        wwwDomain.typeWord("google")
        wwwDomain.typeNonWord(".", hasComposing = true)
        wwwDomain.typeWord("com")
        assertEquals("www.google.com", wwwDomain.text)

        // user@gmail.com
        val email = SimulatedEditor("user@gmail")
        email.typeNonWord(".", hasComposing = true)
        email.typeWord("com")
        assertEquals("user@gmail.com", email.text)

        // Whitespace resets URL context so sentence period after a URL still auto-spaces
        val afterUrl = SimulatedEditor("Visit https://example.com today")
        afterUrl.typeNonWord(".", hasComposing = true)
        assertEquals("Visit https://example.com today. ", afterUrl.text)
    }

    @Test
    fun `suppresses auto-space for URI, email, password, number, phone, and datetime EditorInfo input types`() {
        // Ineligible input types
        assertFalse(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI))
        assertFalse(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertFalse(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS))
        assertFalse(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertFalse(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertFalse(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertFalse(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_NUMBER))
        assertFalse(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertFalse(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL))
        assertFalse(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_PHONE))
        assertFalse(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_DATETIME))

        // Eligible normal text input types
        assertTrue(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_TEXT))
        assertTrue(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE))
        assertTrue(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE))
        assertTrue(PunctuationAutoSpacer.isInputTypeEligible(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))

        // End-to-end check with fieldEligible = false (e.g. URI/email/password field)
        val uriField = SimulatedEditor("example", fieldEligible = false)
        uriField.typeNonWord(".")
        uriField.typeWord("com")
        assertEquals("example.com", uriField.text)
    }

    @Test
    fun `respects autoSpaceEnabled toggle and avoids duplicating an existing following space`() {
        val disabled = SimulatedEditor("hello", autoSpaceEnabled = false)
        disabled.typeNonWord(",", hasComposing = true)
        assertEquals("hello,", disabled.text)

        val midSentence = SimulatedEditor("hello")
        midSentence.typeNonWord(",", hasComposing = true, textAfterCursor = " world")
        assertEquals("hello,", midSentence.text)
    }
}
