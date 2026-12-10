package com.nanovoice.app.ime

/**
 * Pure-Kotlin helper computing how many characters before the cursor represent one whole-word
 * deletion step for SwiftKey-style hold-to-delete-words Backspace.
 *
 * Each step deletes one whole word including any immediately trailing spaces and attached
 * punctuation (e.g. `"hello, world! "` -> deletes `"world! "`, then `"hello, "`), while
 * cleanly handling newlines, standalone punctuation tokens, contractions, and UTF-16 emojis.
 */
object BackspaceWordDeleter {

    private val WORD_TRAILING_PUNCT = setOf(
        '.', ',', '!', '?', ';', ':', ')', ']', '}', '"', '\u201D', '\u00BB', '\u2026'
    )

    fun countCharsToDeleteForWord(textBeforeCursor: CharSequence?): Int {
        if (textBeforeCursor.isNullOrEmpty()) return 0
        val len = textBeforeCursor.length
        var idx = len

        // 1. Consume trailing horizontal whitespace (spaces / tabs) without crossing newlines
        while (idx > 0 && isHorizontalSpace(textBeforeCursor[idx - 1])) {
            idx--
        }

        // If everything before cursor was horizontal spaces, delete them
        if (idx == 0) return len

        // 2. If cursor sits right after a newline (or spaces after a newline), delete that single newline step
        if (textBeforeCursor[idx - 1] == '\n' || textBeforeCursor[idx - 1] == '\r') {
            if (idx == len) {
                idx--
                if (idx > 0 && textBeforeCursor[idx] == '\n' && textBeforeCursor[idx - 1] == '\r') {
                    idx--
                }
            }
            return len - idx
        }

        val ch = textBeforeCursor[idx - 1]

        // 3. Trailing punctuation: if attached directly to a word (e.g. "world! " or "wait... "),
        //    delete both the trailing punctuation AND the word in a single tick.
        //    If standalone (e.g. "one + "), delete only the standalone punctuation token.
        if (ch in WORD_TRAILING_PUNCT) {
            while (idx > 0 && textBeforeCursor[idx - 1] in WORD_TRAILING_PUNCT) {
                idx--
            }
            if (idx > 0 && isWordChar(textBeforeCursor[idx - 1])) {
                while (idx > 0 && isWordChar(textBeforeCursor[idx - 1])) {
                    idx--
                }
            }
            return len - idx
        }

        // 4. Standard word (letters, digits, apostrophes, underscores)
        if (isWordChar(ch)) {
            while (idx > 0 && isWordChar(textBeforeCursor[idx - 1])) {
                idx--
            }
            return len - idx
        }

        // 5. UTF-16 surrogate pair (emoji) — never split a surrogate pair
        if (Character.isLowSurrogate(ch) && idx >= 2 && Character.isHighSurrogate(textBeforeCursor[idx - 2])) {
            idx -= 2
            return len - idx
        }

        // 6. Other non-word symbol cluster (e.g. "---", "==", "@@") up to whitespace or word boundary
        while (idx > 0) {
            val prev = textBeforeCursor[idx - 1]
            if (prev.isWhitespace() || isWordChar(prev) || Character.isLowSurrogate(prev)) {
                break
            }
            idx--
        }
        return (len - idx).coerceAtLeast(1)
    }

    private fun isHorizontalSpace(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\u00A0'

    private fun isWordChar(ch: Char): Boolean =
        ch.isLetterOrDigit() || ch == '\'' || ch == '\u2019' || ch == '_'
}
