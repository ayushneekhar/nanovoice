package com.nanovoice.app.ime

import android.text.InputType

/**
 * Pure, JVM-testable SwiftKey/Gboard-style punctuation auto-spacing state machine.
 *
 * Responsibilities:
 * 1. Auto-inserts a trailing space after `.`, `,`, `!`, `?`, `;`, `:` in eligible text fields.
 * 2. Tracks the source of any auto-inserted trailing space ([AutoSpaceState.WORD] vs
 *    [AutoSpaceState.PUNCTUATION]).
 * 3. Deduplicates a manual Spacebar tap immediately after an auto-inserted punctuation space.
 * 4. Swaps punctuation before an existing auto-inserted space (e.g. `"hello "` + `,` -> `"hello, "`).
 * 5. Strips an auto-inserted punctuation space before chained punctuation / ellipsis / closing
 *    quotes & brackets (`.`, `!`, `?`, `,`, `;`, `:`, `)`, `]`, `}`, `"`, `'`), so `...`, `?!`,
 *    `!!`, `.)`, `."` work naturally without stray spaces.
 * 6. Suppresses auto-space for smart exceptions:
 *    - URI, Email, Password, Number, Phone, and Date/Time EditorInfo input types.
 *    - `.`, `,`, `:` immediately preceded by a digit (`3.14`, `1,000`, `12:30`).
 *    - `.` inside a URL/domain/email token (`http://`, `https://`, `www.`, `www`, `@` without
 *      intervening whitespace), and `:` right after `http`/`https`.
 *    - When the character immediately after the cursor is already a space.
 */
class PunctuationAutoSpacer {

    enum class AutoSpaceState {
        NONE,
        WORD,
        PUNCTUATION
    }

    data class KeyAction(
        val deleteCharsBeforeCursor: Int = 0,
        val textToCommit: String
    )

    data class SpaceAction(
        val consumeWithoutInserting: Boolean
    )

    var state: AutoSpaceState = AutoSpaceState.NONE
        private set

    fun reset() {
        state = AutoSpaceState.NONE
    }

    fun markWordAutoSpace() {
        state = AutoSpaceState.WORD
    }

    fun markPunctuationAutoSpace() {
        state = AutoSpaceState.PUNCTUATION
    }

    /**
     * Handle a non-word key commit (punctuation, closing quote/bracket, digit, or symbol).
     *
     * @param text The key text being inserted (e.g. ".", ",", "!", "?", ";", ":", ")", "\"", "5").
     * @param textBeforeCursor Text immediately preceding the cursor (including any active composing
     *        word that is about to be committed with [text]).
     * @param hasComposing Whether there is currently an active composing word being committed with
     *        this key. When true, there is no trailing auto-space to strip before the cursor.
     * @param autoSpaceEnabled User setting ("Auto-Space After Punctuation").
     * @param fieldEligible Whether the current EditorInfo inputType permits auto-spacing.
     * @param textAfterCursor Optional text immediately after the cursor (used to avoid double
     *        spaces when inserting punctuation mid-sentence before an existing space).
     */
    fun onNonWordKey(
        text: String,
        textBeforeCursor: CharSequence,
        hasComposing: Boolean,
        autoSpaceEnabled: Boolean,
        fieldEligible: Boolean,
        textAfterCursor: CharSequence? = null
    ): KeyAction {
        if (text.length != 1) {
            state = AutoSpaceState.NONE
            return KeyAction(deleteCharsBeforeCursor = 0, textToCommit = text)
        }

        val ch = text[0]
        val isAutoSpacePunct = ch in AUTO_SPACE_PUNCTUATION
        val isChainedPunct = ch in CHAINED_PUNCTUATION

        val hasTrailingSpace = !hasComposing && textBeforeCursor.endsWith(' ')
        val shouldStripAutoSpace = hasTrailingSpace && when (state) {
            AutoSpaceState.PUNCTUATION -> isChainedPunct
            AutoSpaceState.WORD -> isAutoSpacePunct
            AutoSpaceState.NONE -> false
        }

        val deleteCount = if (shouldStripAutoSpace) 1 else 0
        val effectiveBefore = if (deleteCount > 0) {
            textBeforeCursor.subSequence(0, textBeforeCursor.length - deleteCount)
        } else {
            textBeforeCursor
        }

        val shouldAddTrailingSpace = isAutoSpacePunct &&
            autoSpaceEnabled &&
            fieldEligible &&
            !isNextCharSpace(textAfterCursor) &&
            !isSmartException(ch, effectiveBefore)

        return if (shouldAddTrailingSpace) {
            state = AutoSpaceState.PUNCTUATION
            KeyAction(deleteCharsBeforeCursor = deleteCount, textToCommit = "$ch ")
        } else {
            state = AutoSpaceState.NONE
            KeyAction(deleteCharsBeforeCursor = deleteCount, textToCommit = text)
        }
    }

    /**
     * Handle a manual Spacebar tap when there is no active composing word.
     * If a punctuation auto-space was just inserted and is still right before the cursor,
     * consume the flag instead of inserting a duplicate space.
     */
    fun onManualSpace(textBeforeCursor: CharSequence): SpaceAction {
        if (state == AutoSpaceState.PUNCTUATION && textBeforeCursor.endsWith(' ')) {
            state = AutoSpaceState.NONE
            return SpaceAction(consumeWithoutInserting = true)
        }
        state = AutoSpaceState.NONE
        return SpaceAction(consumeWithoutInserting = false)
    }

    companion object {
        val AUTO_SPACE_PUNCTUATION: Set<Char> = setOf('.', ',', '!', '?', ';', ':')

        /**
         * Characters that strip an immediately preceding auto-inserted punctuation space
         * so ellipsis (`...`), chained marks (`?!`, `!!`), and closing quotes/brackets (`.)`, `."`)
         * attach cleanly without stray spaces.
         */
        val CHAINED_PUNCTUATION: Set<Char> = setOf(
            '.', ',', '!', '?', ';', ':',
            ')', ']', '}', '"', '\''
        )

        private val DIGIT_SUPPRESSED_PUNCTUATION: Set<Char> = setOf('.', ',', ':')

        /**
         * Returns true if the Android [EditorInfo.inputType] is a normal text field where
         * automatic space insertion after punctuation is appropriate.
         * Returns false for URI, Email, Password, Number, Phone, and Date/Time fields.
         */
        fun isInputTypeEligible(inputType: Int): Boolean {
            val cls = inputType and InputType.TYPE_MASK_CLASS
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            return when (cls) {
                InputType.TYPE_CLASS_NUMBER,
                InputType.TYPE_CLASS_PHONE,
                InputType.TYPE_CLASS_DATETIME -> false

                InputType.TYPE_CLASS_TEXT -> when (variation) {
                    InputType.TYPE_TEXT_VARIATION_URI,
                    InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                    InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                    InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> false
                    else -> true
                }

                else -> true
            }
        }

        private fun isNextCharSpace(textAfterCursor: CharSequence?): Boolean {
            return !textAfterCursor.isNullOrEmpty() && textAfterCursor[0] == ' '
        }

        private fun isSmartException(punct: Char, textBefore: CharSequence): Boolean {
            if (textBefore.isEmpty()) return false

            val lastChar = textBefore[textBefore.length - 1]
            // Preserve decimals, thousands separators, and times: 3.14, 1,000, 12:30
            if (punct in DIGIT_SUPPRESSED_PUNCTUATION && lastChar.isDigit()) {
                return true
            }

            // Extract current non-whitespace token immediately before the cursor
            val token = currentTokenBeforeCursor(textBefore)
            if (token.isEmpty()) return false

            if (punct == '.') {
                if (isUrlOrEmailToken(token)) return true
            }
            if (punct == ':') {
                if (token.equals("http", ignoreCase = true) ||
                    token.equals("https", ignoreCase = true)
                ) {
                    return true
                }
            }

            return false
        }

        private fun currentTokenBeforeCursor(textBefore: CharSequence): String {
            var start = textBefore.length
            while (start > 0 && !textBefore[start - 1].isWhitespace()) {
                start--
            }
            return textBefore.subSequence(start, textBefore.length).toString()
        }

        private fun isUrlOrEmailToken(token: String): Boolean {
            if (token.contains("://")) return true
            if (token.contains('@')) return true
            if (token.equals("www", ignoreCase = true)) return true
            if (token.startsWith("www.", ignoreCase = true)) return true
            return false
        }
    }
}
