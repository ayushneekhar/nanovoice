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
        autocorrectSuppressed: Boolean = false,
        attachedToIc: Boolean = true
    ) {
        buffer.setLength(0)
        buffer.append(text)
        cursorOffset = text.length
        wordStartOffset = startOffset
        this.attachedToIc = attachedToIc
        modifiedSinceAttach = true
        this.autocorrectSuppressed = autocorrectSuppressed
    }

    fun startDetachedWord(text: String, startOffset: Int = -1) {
        startNewWord(text = text, startOffset = startOffset, autocorrectSuppressed = false, attachedToIc = false)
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
        private const val MAX_STRUCTURED_TOKEN_LEN = 80

        fun isApostrophe(ch: Char): Boolean = ch == '\'' || ch == '\u2019'

        fun isWordBodyChar(ch: Char): Boolean = ch.isLetter() || isApostrophe(ch)

        fun isEmailChar(ch: Char): Boolean =
            ch.isLetterOrDigit() || ch == '.' || ch == '@' || ch == '_' || ch == '-' || ch == '+'

        fun isPhoneChar(ch: Char): Boolean = ch.isDigit() || ch == '+' || ch == '-'

        /**
         * Determines whether typing [ch] should extend the active token in [currentBuffer] as a
         * structured email/handle or phone/numeric token instead of splitting the word.
         */
        fun shouldContinueStructuredToken(
            currentBuffer: String,
            ch: Char,
            isEmailField: Boolean,
            isPhoneOrNumberField: Boolean,
            hasLearnedStructuredPrefix: (String) -> Boolean
        ): Boolean {
            if (currentBuffer.length >= MAX_STRUCTURED_TOKEN_LEN) return false

            if (isPhoneOrNumberField) {
                return ch.isDigit() ||
                    (ch == '+' && currentBuffer.isEmpty()) ||
                    (ch == '-' && currentBuffer.isNotEmpty() && currentBuffer.last().isDigit())
            }

            if (isEmailField) {
                return isEmailChar(ch)
            }

            // Phone / numeric token in a regular text field (e.g. "9876543210" or "+919876543210")
            if (currentBuffer.isEmpty()) {
                return ch.isDigit() || ch == '+'
            }
            if (currentBuffer.all { isPhoneChar(it) }) {
                if (ch.isDigit()) return true
                if (ch == '-' && currentBuffer.last().isDigit()) return true
                // Transition from leading digits into an alphanumeric email local-part (e.g. "99user@...")
                if (ch == '@' || ch == '_' || ch == '.' && hasLearnedStructuredPrefix(currentBuffer + ch)) {
                    return true
                }
                return false
            }

            // Already inside an email token (contains '@') -> keep composing domain chars ('.', '-', letters, digits)
            if (currentBuffer.contains('@')) {
                return ch.isLetterOrDigit() || ch == '.' || ch == '-'
            }

            // Typing '@' right after a local-part transitions into email composing
            if (ch == '@' && currentBuffer.last().isLetterOrDigit()) {
                return true
            }

            // Dotted / underscored / plus-tagged / hyphenated handle: continue if it matches a learned
            // structured prefix (e.g. "j." -> "j.doe@example.com") or continues an already-dotted/underscored prefix
            if (ch == '.' || ch == '_' || ch == '+' || ch == '-') {
                val candidate = currentBuffer + ch
                if (hasLearnedStructuredPrefix(candidate)) return true
                if (ch == '_' && currentBuffer.last().isLetterOrDigit()) return true
            }

            // Digits inside an alphanumeric/email local-part when already structured or matching a learned email
            if (ch.isDigit()) {
                if (currentBuffer.any { it == '.' || it == '_' || it == '@' || it == '+' }) return true
                if (hasLearnedStructuredPrefix(currentBuffer + ch)) return true
            }

            return false
        }

        /**
         * Extracts a contiguous structured token (email or phone-like prefix) immediately before
         * the cursor, or null if none is present. Used to:
         * - Attach an email local-part like `"j.doe"` when the user types `'@'` or `'d'` after `"j."`
         * - Learn a completed email / phone number right before cursor on commit or field finish.
         */
        fun extractStructuredTokenBeforeCursor(textBeforeCursor: CharSequence?): String? {
            val before = textBeforeCursor?.toString().orEmpty()
            if (before.isEmpty()) return null
            var start = before.length
            while (start > 0 && !before[start - 1].isWhitespace()) {
                val c = before[start - 1]
                if (!isEmailChar(c)) break
                start--
            }
            if (start == before.length) return null
            var token = before.substring(start)
            // Trim wrapping sentence punctuation that shouldn't belong to the token
            while (token.isNotEmpty() && token.first() in charArrayOf('.', '-', '_')) {
                token = token.substring(1)
            }
            while (token.isNotEmpty() && token.last() in charArrayOf(',', ';', ':', ')', ']', '}', '"', '\'')) {
                token = token.dropLast(1)
            }
            if (token.isEmpty() || token.length > MAX_STRUCTURED_TOKEN_LEN) return null
            return token
        }

        /**
         * Extracts the previous 1 or 2 tokens immediately before the current composing span for
         * bigram and trigram next-word learning & prediction.
         *
         * Preserves context across clause punctuation (`,`, `;`, `:`) so multi-part addresses like
         * `"42 MG Road, Koramangala, Bengaluru"` learn and predict smoothly, while still resetting
         * context at sentence boundaries (`.`, `!`, `?`, `\n`).
         */
        fun extractPreviousTokensBeforeCurrent(
            textBeforeCursor: CharSequence?,
            skipChars: Int = 0
        ): Pair<String?, String?> {
            val raw = textBeforeCursor?.toString() ?: return null to null
            if (raw.length <= skipChars) return null to null
            var end = raw.length - skipChars
            while (end > 0 && raw[end - 1].isWhitespace()) {
                end--
            }
            if (end <= 0) return null to null
            if (raw[end - 1] in charArrayOf('.', '!', '?', '\n')) {
                return null to null
            }

            fun readBackToken(limitEnd: Int): Pair<String?, Int> {
                var pos = limitEnd
                while (pos > 0 && (raw[pos - 1].isWhitespace() || raw[pos - 1] in charArrayOf(',', ';', ':'))) {
                    if (raw[pos - 1] == '\n') return null to pos
                    pos--
                }
                if (pos <= 0 || raw[pos - 1] in charArrayOf('.', '!', '?', '\n')) {
                    return null to pos
                }
                val tokenEnd = pos
                while (pos > 0 && (raw[pos - 1].isLetterOrDigit() || isApostrophe(raw[pos - 1]) || raw[pos - 1] == '-')) {
                    pos--
                }
                val tok = raw.substring(pos, tokenEnd).trim('-')
                return (tok.ifEmpty { null }) to pos
            }

            val (prev1, posAfter1) = readBackToken(end)
            if (prev1 == null) return null to null
            val (prev2, _) = readBackToken(posAfter1)
            return prev1 to prev2
        }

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
