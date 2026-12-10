package com.nanovoice.app.ime

import org.junit.Assert.assertEquals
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
}
