package com.nanovoice.app.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCommandProcessorTest {

    private class FakeVoiceBuffer(initial: String = "") : VoiceTextBuffer {
        val sb = StringBuilder(initial)
        val text: String get() = sb.toString()

        override fun textBeforeCursor(maxChars: Int): String {
            if (sb.isEmpty() || maxChars <= 0) return ""
            val start = (sb.length - maxChars).coerceAtLeast(0)
            return sb.substring(start)
        }

        override fun commitText(text: String) {
            sb.append(text)
        }

        override fun deleteBeforeCursor(charCount: Int) {
            val count = charCount.coerceIn(0, sb.length)
            sb.delete(sb.length - count, sb.length)
        }
    }

    @Test
    fun `standalone voice editing commands execute cleanly with 1-tap undo to literal text`() {
        // 1. "New line." -> \n, undo restores literal " New line."
        val buf1 = FakeVoiceBuffer("Hello world")
        val hist1 = ArrayDeque(listOf("Hello world"))
        val out1 = VoiceCommandProcessor.execute(buf1, hist1, "New line.", commandsEnabled = true)
        assertTrue(out1.commandFired)
        assertEquals("New line", out1.commandSummary)
        assertEquals("Hello world\n", buf1.text)
        assertNotNull(out1.undoSnapshot)
        assertTrue(VoiceCommandProcessor.undo(buf1, hist1, out1.undoSnapshot!!))
        assertEquals("Hello world New line.", buf1.text)

        // 2. "New paragraph." -> \n\n, undo restores literal
        val buf2 = FakeVoiceBuffer("First paragraph.")
        val hist2 = ArrayDeque(listOf("First paragraph."))
        val out2 = VoiceCommandProcessor.execute(buf2, hist2, "New paragraph.", commandsEnabled = true)
        assertTrue(out2.commandFired)
        assertEquals("New paragraph", out2.commandSummary)
        assertEquals("First paragraph.\n\n", buf2.text)
        assertTrue(VoiceCommandProcessor.undo(buf2, hist2, out2.undoSnapshot!!))
        assertEquals("First paragraph. New paragraph.", buf2.text)

        // 3. "Bullet point." -> \n• , undo restores literal
        val buf3 = FakeVoiceBuffer("Shopping list")
        val hist3 = ArrayDeque(listOf("Shopping list"))
        val out3 = VoiceCommandProcessor.execute(buf3, hist3, "Bullet point.", commandsEnabled = true)
        assertTrue(out3.commandFired)
        assertEquals("Bullet point", out3.commandSummary)
        assertEquals("Shopping list\n• ", buf3.text)
        assertTrue(VoiceCommandProcessor.undo(buf3, hist3, out3.undoSnapshot!!))
        assertEquals("Shopping list Bullet point.", buf3.text)
    }

    @Test
    fun `scratch that and undo last delete last dictated utterance cleanly and undo restores both`() {
        val buf = FakeVoiceBuffer()
        val history = ArrayDeque<String>()

        VoiceCommandProcessor.execute(buf, history, "First sentence.", commandsEnabled = true)
        VoiceCommandProcessor.execute(buf, history, "Meet at five.", commandsEnabled = true)
        assertEquals("First sentence. Meet at five.", buf.text)

        // "Scratch that." deletes only " Meet at five."
        val scratchOut = VoiceCommandProcessor.execute(buf, history, "Scratch that.", commandsEnabled = true)
        assertTrue(scratchOut.commandFired)
        assertEquals("Scratch that", scratchOut.commandSummary)
        assertEquals("First sentence.", buf.text)

        // Tapping 1-tap Undo restores the deleted utterance AND types literal " Scratch that."
        assertTrue(VoiceCommandProcessor.undo(buf, history, scratchOut.undoSnapshot!!))
        assertEquals("First sentence. Meet at five. Scratch that.", buf.text)

        // "Undo last" alias also works cleanly
        val buf2 = FakeVoiceBuffer()
        val hist2 = ArrayDeque<String>()
        VoiceCommandProcessor.execute(buf2, hist2, "Hello there.", commandsEnabled = true, appendTrailingSpace = true)
        VoiceCommandProcessor.execute(buf2, hist2, "Wrong part.", commandsEnabled = true, appendTrailingSpace = true)
        assertEquals("Hello there. Wrong part. ", buf2.text)

        val undoLast = VoiceCommandProcessor.execute(buf2, hist2, "Undo last.", commandsEnabled = true)
        assertTrue(undoLast.commandFired)
        assertEquals("Hello there. ", buf2.text)
    }

    @Test
    fun `scratch that does not delete unrelated text when nothing was dictated`() {
        val buf = FakeVoiceBuffer("Manually typed note")
        val history = ArrayDeque<String>()

        val outcome = VoiceCommandProcessor.execute(buf, history, "Scratch that.", commandsEnabled = true)
        assertTrue(outcome.commandFired)
        assertEquals("Manually typed note", buf.text)
        assertNotNull(outcome.nothingToUndoMessage)

        // Undo still lets user insert the literal words " Scratch that."
        assertTrue(VoiceCommandProcessor.undo(buf, history, outcome.undoSnapshot!!))
        assertEquals("Manually typed note Scratch that.", buf.text)
    }

    @Test
    fun `delete last word removes previous word and undo restores deleted word plus literal phrase`() {
        val buf = FakeVoiceBuffer("Send the report to Bob")
        val history = ArrayDeque(listOf("Send the report to Bob"))

        val outcome = VoiceCommandProcessor.execute(buf, history, "Delete last word.", commandsEnabled = true)
        assertTrue(outcome.commandFired)
        assertEquals("Delete last word", outcome.commandSummary)
        assertEquals("Send the report to ", buf.text)

        assertTrue(VoiceCommandProcessor.undo(buf, history, outcome.undoSnapshot!!))
        assertEquals("Send the report to Bob Delete last word.", buf.text)
    }

    @Test
    fun `trailing and delimiter-bounded commands work inline with vocab transform`() {
        val buf = FakeVoiceBuffer()
        val history = ArrayDeque<String>()

        val out1 = VoiceCommandProcessor.execute(
            buffer = buf,
            utteranceHistory = history,
            rawUtterance = "Check tail scale, new line, open jelly fin.",
            commandsEnabled = true,
            vocabTransform = { VocabularyReplacer.apply(it, VocabularyReplacer.DEFAULT_ENTRIES) }
        )
        assertTrue(out1.commandFired)
        assertEquals("Check Tailscale\nOpen Jellyfin.", buf.text)

        // Inline bullet points
        val buf2 = FakeVoiceBuffer()
        val hist2 = ArrayDeque<String>()
        val out2 = VoiceCommandProcessor.execute(
            buffer = buf2,
            utteranceHistory = hist2,
            rawUtterance = "Tasks: bullet point buy milk, bullet point call amreeta.",
            commandsEnabled = true,
            vocabTransform = { VocabularyReplacer.apply(it, VocabularyReplacer.DEFAULT_ENTRIES) }
        )
        assertTrue(out2.commandFired)
        assertEquals("Tasks:\n• Buy milk\n• Call Amrita.", buf2.text)

        // Inline clause cancellation: "Meet at five, scratch that, meet at six."
        val buf3 = FakeVoiceBuffer("Hi")
        val hist3 = ArrayDeque(listOf("Hi"))
        val out3 = VoiceCommandProcessor.execute(
            buffer = buf3,
            utteranceHistory = hist3,
            rawUtterance = "Meet at five, scratch that, meet at six.",
            commandsEnabled = true
        )
        assertTrue(out3.commandFired)
        assertEquals("Hi meet at six.", buf3.text)
        assertTrue(VoiceCommandProcessor.undo(buf3, hist3, out3.undoSnapshot!!))
        assertEquals("Hi Meet at five, scratch that, meet at six.", buf3.text)
    }

    @Test
    fun `trailing auto-space from live streaming is stripped cleanly before newline and restored on undo`() {
        val buf = FakeVoiceBuffer("Hello world ")
        val history = ArrayDeque(listOf("Hello world "))

        val out = VoiceCommandProcessor.execute(buf, history, "new line", commandsEnabled = true)
        assertTrue(out.commandFired)
        assertEquals("Hello world\n", buf.text)

        assertTrue(VoiceCommandProcessor.undo(buf, history, out.undoSnapshot!!))
        assertEquals("Hello world new line", buf.text)
    }

    @Test
    fun `bullet point after existing newline avoids double blank line`() {
        val buf = FakeVoiceBuffer("Header\n")
        val history = ArrayDeque<String>()

        val out = VoiceCommandProcessor.execute(buf, history, "Bullet point first item", commandsEnabled = true)
        assertTrue(out.commandFired)
        assertEquals("Header\n• First item", buf.text)
    }

    @Test
    fun `guards strictly prevent false triggers inside normal prose sentences`() {
        val proseSentences = listOf(
            "We opened a new line of credit.",
            "Look at the new line of phones.",
            "I need a new line.",
            "Start a new paragraph here.",
            "The new paragraph looks great.",
            "Add a bullet point to the slide.",
            "Each bullet point needs a verb.",
            "New line of credit is approved.",
            "Can you scratch that itch for me?",
            "I will never scratch that.",
            "Did you just scratch that car?",
            "We need to undo last week's deployment.",
            "Please don't undo last change.",
            "Don't delete last word from the prompt.",
            "Never delete last word manually."
        )

        for (sentence in proseSentences) {
            val parsed = VoiceCommandProcessor.parse(sentence, enabled = true)
            assertFalse(
                "Expected false-trigger guard to keep prose verbatim: '$sentence', got ${parsed.triggeredCommands}",
                parsed.hasCommands
            )
            val buf = FakeVoiceBuffer()
            val hist = ArrayDeque<String>()
            val out = VoiceCommandProcessor.execute(buf, hist, sentence, commandsEnabled = true)
            assertFalse("Command should not fire for: '$sentence'", out.commandFired)
            assertEquals(sentence, buf.text)
        }
    }

    @Test
    fun `disabling voice commands toggle keeps all command phrases literal`() {
        val buf = FakeVoiceBuffer("Hello")
        val hist = ArrayDeque(listOf("Hello"))
        val out = VoiceCommandProcessor.execute(buf, hist, "New line.", commandsEnabled = false)
        assertFalse(out.commandFired)
        assertEquals("Hello New line.", buf.text)
    }
}
