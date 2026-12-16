package com.nanovoice.app.keyboard.snippets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class SnippetEngineTest {

    private fun sampleSnippets() = listOf(
        SnippetEntry(id = 1, trigger = ";em", expansion = "ayush@example.com"),
        SnippetEntry(id = 2, trigger = ";upi", expansion = "ayush@okaxis"),
        SnippetEntry(id = 3, trigger = ";addr", expansion = "42 MG Road\nKoramangala, Bengaluru"),
        SnippetEntry(id = 4, trigger = ";gh", expansion = "https://github.com/ayushlive"),
        SnippetEntry(id = 5, trigger = ";log", expansion = "Update ({date} {time}): "),
        SnippetEntry(id = 6, trigger = ";date", expansion = "{date}"),
        SnippetEntry(id = 7, trigger = "myemail", expansion = "work@example.com")
    )

    private fun fixedUtcMillis(year: Int, month1Based: Int, day: Int, hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
            clear()
            set(year, month1Based - 1, day, hour, minute, 0)
        }
        return cal.timeInMillis
    }

    @Test
    fun `matches exact prefix triggers and surfaces expanded text as primary center suggestion`() {
        val snippets = sampleSnippets()

        val emailMatch = SnippetEngine.findMatches("Send to ;em", snippets)
        assertNotNull(emailMatch)
        assertEquals(";em", emailMatch!!.matchedToken)
        assertTrue(emailMatch.primary.isExactMatch)
        assertEquals("ayush@example.com", emailMatch.primary.expandedText)
        assertEquals("ayush@example.com", emailMatch.primary.chipPreview)

        // Case-insensitive trigger matching
        val upperMatch = SnippetEngine.findMatches(";UPI", snippets)
        assertNotNull(upperMatch)
        assertEquals(";UPI", upperMatch!!.matchedToken)
        assertEquals("ayush@okaxis", upperMatch.primary.expandedText)

        // Plain word exact trigger works ONLY on exact match, never on prefix
        assertNull(SnippetEngine.findMatches("myem", snippets))
        val plainExact = SnippetEngine.findMatches("myemail", snippets)
        assertNotNull(plainExact)
        assertEquals("work@example.com", plainExact!!.primary.expandedText)
    }

    @Test
    fun `prefix matching surfaces punctuated shortcuts after 2 chars without false triggers on single char or prose`() {
        val snippets = sampleSnippets()

        // Single ';' alone should not spam suggestions before user types a character
        assertNull(SnippetEngine.findMatches(";", snippets))

        // Typing ";ad" matches ";addr" as a prefix suggestion
        val prefixMatch = SnippetEngine.findMatches("Ship to ;ad", snippets)
        assertNotNull(prefixMatch)
        assertEquals(";ad", prefixMatch!!.matchedToken)
        assertFalse(prefixMatch.primary.isExactMatch)
        assertEquals("42 MG Road\nKoramangala, Bengaluru", prefixMatch.primary.expandedText)
        // Multi-line preview collapses cleanly to a single line with ellipsis
        assertFalse(prefixMatch.primary.chipPreview.contains('\n'))
        assertTrue(prefixMatch.primary.chipPreview.length <= 26)

        // Multiple snippets sharing a prefix put shortest/exact first and extras in alternatives
        val multiSnippets = listOf(
            SnippetEntry(id = 1, trigger = ";em", expansion = "personal@example.com"),
            SnippetEntry(id = 2, trigger = ";emw", expansion = "work@example.com"),
            SnippetEntry(id = 3, trigger = ";em2", expansion = "backup@example.com")
        )
        val multi = SnippetEngine.findMatches(";em", multiSnippets)
        assertNotNull(multi)
        assertEquals("personal@example.com", multi!!.primary.expandedText)
        assertEquals(2, multi.alternatives.size)
        assertTrue(multi.alternatives.any { it.expandedText == "work@example.com" })
        assertTrue(multi.alternatives.any { it.expandedText == "backup@example.com" })

        // Normal English prose does not match
        assertNull(SnippetEngine.findMatches("hello world", snippets))
        assertNull(SnippetEngine.findMatches("email ", snippets))
    }

    @Test
    fun `substitutes dynamic date and time variables deterministically across timezones`() {
        // 2026-12-16 06:17 UTC == 2026-12-16 11:47 IST (UTC+5:30)
        val ts = fixedUtcMillis(2026, 12, 16, 6, 17)

        assertEquals(
            "Update (2026-12-16 06:17): ",
            SnippetEngine.expandTemplate(
                template = "Update ({date} {time}): ",
                nowMs = ts,
                timeZone = TimeZone.getTimeZone("UTC"),
                locale = Locale.US
            )
        )

        assertEquals(
            "IST 2026-12-16 @ 11:47",
            SnippetEngine.expandTemplate(
                template = "IST {DATE} @ {Time}",
                nowMs = ts,
                timeZone = TimeZone.getTimeZone("Asia/Kolkata"),
                locale = Locale.US
            )
        )

        val match = SnippetEngine.findMatches(
            textBeforeCursor = "Note ;log",
            snippets = sampleSnippets(),
            nowMs = ts,
            timeZone = TimeZone.getTimeZone("UTC"),
            locale = Locale.US
        )
        assertNotNull(match)
        assertEquals("Update (2026-12-16 06:17): ", match!!.primary.expandedText)
    }

    @Test
    fun `trigger normalization, validation, and leading prefix char extraction work reliably`() {
        assertEquals(";em", SnippetEngine.normalizeTrigger("  ;EM  "))
        assertEquals("", SnippetEngine.normalizeTrigger("   "))
        assertEquals("", SnippetEngine.normalizeTrigger(";my email"))
        assertEquals("", SnippetEngine.normalizeTrigger(";" + "a".repeat(40)))
        assertTrue(SnippetEngine.isValidTrigger(";upi"))
        assertFalse(SnippetEngine.isValidTrigger("has space"))

        val prefixChars = SnippetEngine.leadingPrefixChars(
            listOf(
                SnippetEntry(trigger = ";em", expansion = "a@b.com"),
                SnippetEntry(trigger = "/sig", expansion = "Regards"),
                SnippetEntry(trigger = "plain", expansion = "text")
            )
        )
        assertEquals(setOf(';', '/'), prefixChars)
    }
}
