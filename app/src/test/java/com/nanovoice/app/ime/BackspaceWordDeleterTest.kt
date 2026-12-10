package com.nanovoice.app.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackspaceWordDeleterTest {

    private fun deleteOneWord(text: String): String {
        val count = BackspaceWordDeleter.countCharsToDeleteForWord(text)
        return text.dropLast(count)
    }

    @Test
    fun `deletes multiple words one by one cleanly`() {
        var text = "one two three"
        text = deleteOneWord(text)
        assertEquals("one two ", text)

        text = deleteOneWord(text)
        assertEquals("one ", text)

        text = deleteOneWord(text)
        assertEquals("", text)

        assertEquals(0, BackspaceWordDeleter.countCharsToDeleteForWord(""))
    }

    @Test
    fun `deletes word together with trailing spaces`() {
        assertEquals("hello ", deleteOneWord("hello world   "))
        assertEquals("", deleteOneWord("hello "))
        assertEquals("", deleteOneWord("   "))
    }

    @Test
    fun `deletes word together with attached trailing punctuation and spaces`() {
        var text = "hello, world! "
        text = deleteOneWord(text)
        assertEquals("hello, ", text)

        text = deleteOneWord(text)
        assertEquals("", text)

        assertEquals("", deleteOneWord("Wait... "))
        assertEquals("I ", deleteOneWord("I don't, "))
        assertEquals("she said \"", deleteOneWord("she said \"yes\"! "))
        assertEquals("she said ", deleteOneWord("she said \""))
    }

    @Test
    fun `deletes standalone punctuation tokens without eating preceding word across space`() {
        var text = "one + two"
        text = deleteOneWord(text)
        assertEquals("one + ", text)

        text = deleteOneWord(text)
        assertEquals("one ", text)

        text = deleteOneWord(text)
        assertEquals("", text)

        assertEquals("hello ", deleteOneWord("hello --- "))
    }

    @Test
    fun `handles newlines cleanly without crossing lines on a single word tick`() {
        var text = "first line\nsecond"
        text = deleteOneWord(text)
        assertEquals("first line\n", text)

        text = deleteOneWord(text)
        assertEquals("first line", text)

        text = deleteOneWord(text)
        assertEquals("first ", text)

        // Trailing spaces on a blank line delete only the spaces first, then the newline
        assertEquals("first\n", deleteOneWord("first\n   "))
        assertEquals("first", deleteOneWord("first\r\n"))
    }

    @Test
    fun `deletes emoji surrogate pairs intact without corrupting UTF-16`() {
        val text = "hello 😀 "
        val after = deleteOneWord(text)
        assertEquals("hello ", after)
    }

    @Test
    fun `word repeat interval starts at 200ms, accelerates monotonically, and clamps at floor`() {
        // Non-positive or first word stays at initial deliberate cadence
        assertEquals(
            BackspaceWordDeleter.INITIAL_WORD_REPEAT_INTERVAL_MS,
            BackspaceWordDeleter.wordRepeatIntervalMs(0)
        )
        assertEquals(
            BackspaceWordDeleter.INITIAL_WORD_REPEAT_INTERVAL_MS,
            BackspaceWordDeleter.wordRepeatIntervalMs(-3)
        )
        assertEquals(200L, BackspaceWordDeleter.wordRepeatIntervalMs(1))

        // Strictly accelerates across the ramp window
        var prev = BackspaceWordDeleter.wordRepeatIntervalMs(1)
        for (word in 2..(BackspaceWordDeleter.ACCELERATION_RAMP_WORDS + 1)) {
            val current = BackspaceWordDeleter.wordRepeatIntervalMs(word)
            assertTrue(
                "Expected interval at word $word ($current ms) < previous ($prev ms)",
                current < prev
            )
            assertTrue(
                "Expected interval at word $word ($current ms) >= floor (${BackspaceWordDeleter.MIN_WORD_REPEAT_INTERVAL_MS} ms)",
                current >= BackspaceWordDeleter.MIN_WORD_REPEAT_INTERVAL_MS
            )
            prev = current
        }

        // Clamps cleanly at the floor for sustained holds
        assertEquals(
            BackspaceWordDeleter.MIN_WORD_REPEAT_INTERVAL_MS,
            BackspaceWordDeleter.wordRepeatIntervalMs(BackspaceWordDeleter.ACCELERATION_RAMP_WORDS + 1)
        )
        assertEquals(
            BackspaceWordDeleter.MIN_WORD_REPEAT_INTERVAL_MS,
            BackspaceWordDeleter.wordRepeatIntervalMs(20)
        )
        assertEquals(
            BackspaceWordDeleter.MIN_WORD_REPEAT_INTERVAL_MS,
            BackspaceWordDeleter.wordRepeatIntervalMs(100)
        )
    }

    @Test
    fun `haptic intensity scales down smoothly as word deletion accelerates`() {
        val initial = BackspaceWordDeleter.wordRepeatHapticIntensity(1)
        assertEquals(1.0f, initial, 0.001f)

        var prev = initial
        for (word in 2..(BackspaceWordDeleter.ACCELERATION_RAMP_WORDS + 1)) {
            val current = BackspaceWordDeleter.wordRepeatHapticIntensity(word)
            assertTrue("Expected intensity at word $word ($current) <= previous ($prev)", current <= prev)
            assertTrue(
                "Expected intensity at word $word ($current) >= min (${BackspaceWordDeleter.MIN_REPEAT_HAPTIC_INTENSITY})",
                current >= BackspaceWordDeleter.MIN_REPEAT_HAPTIC_INTENSITY - 0.0001f
            )
            prev = current
        }

        val maxSpeedIntensity = BackspaceWordDeleter.wordRepeatHapticIntensity(50)
        assertEquals(BackspaceWordDeleter.MIN_REPEAT_HAPTIC_INTENSITY, maxSpeedIntensity, 0.001f)
    }
}
