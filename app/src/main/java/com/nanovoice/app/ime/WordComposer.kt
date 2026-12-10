package com.nanovoice.app.ime

/**
 * Snapshot of an existing word surrounding the editor cursor.
 */
data class WordBoundary(
    val beforeWord: String,
    val afterWord: String,
    val fullWord: String,
    val cursorOffsetInWord: Int,
    val wordStartOffset: Int,
    val wordEndOffset: Int
)

/**
 * Pure-Kotlin state machine for context-aware word composing, cursor-in-word re-attaching,
 * mid-word edits, and per-word autocorrect suppression after an undo/revert.
 */
class WordComposer {

    private val buffer = StringBuilder()

    val word: String get() = buffer.toString()
    val length: Int get() = buffer.length
    val isEmpty: Boolean get() = buffer.isEmpty()
    val isNotEmpty: Boolean get() = buffer.isNotEmpty()

    var cursorOffset: Int = 0
        private set

    /** Absolute start offset of the composing word in the editor, or -1 if unknown. */
    var wordStartOffset: Int = -1
        private set

    /** Whether the editor's InputConnection currently has an active composing span matching [word]. */
    var attachedToIc: Boolean = false

    /**
     * True if the user typed or deleted at least one character in this composing span.
     * Untouched re-attached words (cursor merely tapped onto an existing word) won't be
     * auto-replaced on Space, while still offering 1-tap suggestions & autocorrect-revert chips.
     */
    var modifiedSinceAttach: Boolean = false
        private set

    /**
     * True immediately after an autocorrect undo (via Backspace or revert chip) so pressing
     * Space/punctuation keeps the reverted word verbatim without re-autocorrecting it.
     * Automatically resets on further edits or when moving to a new word via [clear].
     */
    var autocorrectSuppressed: Boolean = false

    val isCursorAtEnd: Boolean get() = cursorOffset == buffer.length
    val isCursorMidWord: Boolean get() = buffer.isNotEmpty() && cursorOffset < buffer.length
    val charsBeforeCursor: Int get() = cursorOffset
    val charsAfterCursor: Int get() = (buffer.length - cursorOffset).coerceAtLeast(0)
    val wordEndOffset: Int get() = if (wordStartOffset >= 0) wordStartOffset + buffer.length else -1

    fun startNewWord(
        text: String,
        startOffset: Int = -1,
        autocorrectSuppressed: Boolean = false
    ) {
        buffer.setLength(0)
        buffer.append(text)
        cursorOffset = text.length
        wordStartOffset = startOffset
        attachedToIc = true
        modifiedSinceAttach = true
        this.autocorrectSuppressed = autocorrectSuppressed
    }

    fun attachExisting(boundary: WordBoundary, attachedToIc: Boolean) {
        buffer.setLength(0)
        buffer.append(boundary.fullWord)
        cursorOffset = boundary.cursorOffsetInWord.coerceIn(0, buffer.length)
        wordStartOffset = boundary.wordStartOffset
        this.attachedToIc = attachedToIc
        modifiedSinceAttach = false
        autocorrectSuppressed = false
    }

    fun updateCursorOffsetInCurrentWord(newCursorOffset: Int, newWordStartOffset: Int = wordStartOffset) {
        cursorOffset = newCursorOffset.coerceIn(0, buffer.length)
        wordStartOffset = newWordStartOffset
    }

    fun insertAtCursor(text: String) {
        if (text.isEmpty()) return
        val pos = cursorOffset.coerceIn(0, buffer.length)
        buffer.insert(pos, text)
        cursorOffset = pos + text.length
        modifiedSinceAttach = true
        autocorrectSuppressed = false
    }

    fun deleteCharBeforeCursor(): Boolean {
        if (cursorOffset <= 0 || buffer.isEmpty()) return false
        buffer.deleteCharAt(cursorOffset - 1)
        cursorOffset--
        modifiedSinceAttach = true
        autocorrectSuppressed = false
        return true
    }

    fun shouldAutoApplyAutocorrect(
        allowAutocorrect: Boolean,
        autocorrectEnabled: Boolean,
        candidateAutoApply: Boolean,
        candidateWord: String,
        sessionSuppressed: Boolean
    ): Boolean {
        if (!allowAutocorrect || !autocorrectEnabled) return false
        if (!modifiedSinceAttach || autocorrectSuppressed || sessionSuppressed) return false
        if (!isCursorAtEnd) return false
        if (!candidateAutoApply || candidateWord.isEmpty()) return false
        return candidateWord != word
    }

    fun clear() {
        buffer.setLength(0)
        cursorOffset = 0
        wordStartOffset = -1
        attachedToIc = false
        modifiedSinceAttach = false
        autocorrectSuppressed = false
    }

    companion object {
        private const val MAX_RECOMPOSE_WORD_LEN = 48

        fun isApostrophe(ch: Char): Boolean = ch == '\'' || ch == '\u2019'

        fun isWordBodyChar(ch: Char): Boolean = ch.isLetter() || isApostrophe(ch)

        /**
         * Inspects text immediately before and after the cursor to detect if the cursor is
         * inside or immediately at the end of an existing word (with no whitespace separating
         * the cursor from preceding word characters).
         *
         * Returns `null` when the cursor is after whitespace/punctuation, at the start of a word
         * (`|develop`), inside a digit-attached identifier (`v2beta`), or after a closing quote.
         */
        fun findWordAtCursor(
            textBeforeCursor: CharSequence?,
            textAfterCursor: CharSequence?,
            cursorPos: Int = -1,
            includeTrailingApostrophe: Boolean = false
        ): WordBoundary? {
            val before = textBeforeCursor?.toString().orEmpty()
            val after = textAfterCursor?.toString().orEmpty()
            if (before.isEmpty()) return null

            var start = before.length
            while (start > 0 && isWordBodyChar(before[start - 1])) {
                start--
            }
            if (start == before.length) return null

            // Trim leading apostrophes (e.g. opening single quote in "'develop|")
            while (start < before.length && isApostrophe(before[start])) {
                start++
            }
            if (start == before.length) return null

            // Don't re-compose alphanumeric codes/tokens directly attached to digits (e.g. "v2beta|")
            if (start > 0 && before[start - 1].isDigit()) return null

            var afterEnd = 0
            while (afterEnd < after.length && isWordBodyChar(after[afterEnd])) {
                afterEnd++
            }
            // Trim trailing apostrophes (e.g. closing single quote in "dev|elop'")
            while (afterEnd > 0 && isApostrophe(after[afterEnd - 1])) {
                afterEnd--
            }
            // Don't re-compose tokens directly attached to trailing digits (e.g. "dev|123")
            if (afterEnd < after.length && after[afterEnd].isDigit()) return null

            val beforeWord = before.substring(start)
            val afterWord = after.substring(0, afterEnd)

            // If cursor sits right after an apostrophe ("'hello'|" vs "don'|t" vs "don'|" + typing 't'):
            // Only keep it when followed by a letter or when actively typing a letter right after it.
            if (isApostrophe(beforeWord.last())) {
                val followedByLetter = afterWord.isNotEmpty() && afterWord[0].isLetter()
                val precededByLetter = beforeWord.length >= 2 && beforeWord[beforeWord.length - 2].isLetter()
                if (!followedByLetter && !(includeTrailingApostrophe && precededByLetter)) {
                    return null
                }
            }

            val fullWord = beforeWord + afterWord
            if (fullWord.length > MAX_RECOMPOSE_WORD_LEN || fullWord.none { it.isLetter() }) {
                return null
            }

            val wordStartOffset = if (cursorPos >= beforeWord.length) cursorPos - beforeWord.length else -1
            val wordEndOffset = if (wordStartOffset >= 0) wordStartOffset + fullWord.length else -1

            return WordBoundary(
                beforeWord = beforeWord,
                afterWord = afterWord,
                fullWord = fullWord,
                cursorOffsetInWord = beforeWord.length,
                wordStartOffset = wordStartOffset,
                wordEndOffset = wordEndOffset
            )
        }
    }
}
