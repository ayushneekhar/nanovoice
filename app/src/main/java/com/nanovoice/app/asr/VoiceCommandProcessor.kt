package com.nanovoice.app.asr

import com.nanovoice.app.ime.BackspaceWordDeleter

/**
 * Deterministic spoken voice editing commands recognized on final ASR utterances.
 */
enum class VoiceCommandType(val label: String) {
    NEW_LINE("New line"),
    NEW_PARAGRAPH("New paragraph"),
    SCRATCH_THAT("Scratch that"),
    DELETE_LAST_WORD("Delete last word"),
    BULLET_POINT("Bullet point")
}

/**
 * Ordered action emitted by [VoiceCommandProcessor.parse].
 */
sealed class VoiceAction {
    data class InsertText(val text: String, val capitalizeAfterCommand: Boolean = false) : VoiceAction()
    data class ExecuteCommand(
        val type: VoiceCommandType,
        val matchedPhrase: String
    ) : VoiceAction()
}

data class VoiceCommandParseResult(
    val rawUtterance: String,
    val actions: List<VoiceAction>,
    val triggeredCommands: List<VoiceCommandType>
) {
    val hasCommands: Boolean get() = triggeredCommands.isNotEmpty()
}

/**
 * Lightweight abstraction over an editor buffer (backed by Android's InputConnection in production
 * and a StringBuilder in JVM unit tests).
 */
interface VoiceTextBuffer {
    fun textBeforeCursor(maxChars: Int): String
    fun commitText(text: String)
    fun deleteBeforeCursor(charCount: Int)
}

/**
 * Captures everything needed to cleanly undo a voice command via the 1-tap toolbar "Undo" chip
 * and restore the exact literal spoken words the user would have gotten if commands were off.
 */
data class VoiceCommandUndoSnapshot(
    val commandLabel: String,
    val insertedText: String,
    val deletedText: String,
    val literalCommitText: String,
    val restoredHistoryEntries: List<String> = emptyList(),
    val addedHistoryEntriesCount: Int = 0
)

data class VoiceExecutionOutcome(
    val commandFired: Boolean,
    val commandSummary: String = "",
    val undoSnapshot: VoiceCommandUndoSnapshot? = null,
    val nothingToUndoMessage: String? = null
)

/**
 * Zero-latency, deterministic voice editing command processor for final ASR utterances.
 *
 * Supported commands (when spoken standalone or as trailing / delimiter-bounded phrases):
 * - `"new line"` -> `\n`
 * - `"new paragraph"` -> `\n\n`
 * - `"scratch that"` / `"undo last"` -> deletes the last dictated utterance cleanly
 * - `"delete last word"` -> deletes the previous word cleanly
 * - `"bullet point"` -> `\n• `
 *
 * Strictly guards against false triggers inside normal English prose (e.g.
 * `"We opened a new line of credit"`, `"Can you scratch that itch?"`,
 * `"Add a bullet point to the slide"`, `"Don't undo last week's changes"`).
 *
 * Pure Kotlin with zero Android dependencies for deterministic JVM unit testing.
 */
object VoiceCommandProcessor {

    private data class WordToken(
        val raw: String,
        val lower: String,
        val start: Int,
        val end: Int
    )

    private data class CommandPhraseSpec(
        val words: List<String>,
        val type: VoiceCommandType,
        val isDestructive: Boolean
    )

    private val COMMAND_SPECS = listOf(
        CommandPhraseSpec(listOf("delete", "last", "word"), VoiceCommandType.DELETE_LAST_WORD, isDestructive = true),
        CommandPhraseSpec(listOf("new", "paragraph"), VoiceCommandType.NEW_PARAGRAPH, isDestructive = false),
        CommandPhraseSpec(listOf("new", "line"), VoiceCommandType.NEW_LINE, isDestructive = false),
        CommandPhraseSpec(listOf("bullet", "point"), VoiceCommandType.BULLET_POINT, isDestructive = false),
        CommandPhraseSpec(listOf("scratch", "that"), VoiceCommandType.SCRATCH_THAT, isDestructive = true),
        CommandPhraseSpec(listOf("undo", "last"), VoiceCommandType.SCRATCH_THAT, isDestructive = true)
    )

    private val DELIMITER_CHARS = setOf('.', '!', '?', ',', ';', ':', '\n', '\r')
    private val CLAUSE_STRIP_BEFORE_CMD = setOf(',', ';')
    private val COMMAND_ATTACHED_PUNCT = setOf('.', '!', '?', ',', ';', ':')

    // Words immediately preceding "new line" / "new paragraph" / "bullet point" without punctuation
    // that strongly indicate a normal English noun phrase rather than an editing command.
    private val PROSE_PRECEDERS = setOf(
        "a", "an", "the", "this", "that", "these", "those",
        "my", "your", "his", "her", "its", "our", "their",
        "one", "two", "three", "each", "every", "another", "other",
        "some", "any", "no", "first", "second", "third", "next", "last",
        "single", "extra", "whole", "entire", "brand", "great", "good",
        "bad", "old", "big", "small", "long", "short", "main", "key",
        "final", "top", "bottom", "favorite", "favourite",
        "in", "on", "to", "for", "with", "as", "of", "from", "into", "about", "like",
        "start", "started", "add", "added", "write", "wrote", "make", "made",
        "insert", "create", "created", "open", "opened", "need", "needed",
        "want", "wanted", "use", "used", "has", "have", "had",
        "is", "was", "are", "were", "be", "being", "been"
    )

    // Words immediately following a formatting phrase without punctuation that strongly indicate
    // a normal English noun phrase (e.g. "new line of credit", "bullet point about budget").
    private val PROSE_FOLLOWERS = setOf(
        "of", "is", "was", "are", "were", "looks", "look", "seems", "seem",
        "has", "have", "had", "will", "would", "can", "could", "should", "must",
        "needs", "need", "for", "about", "in", "on", "at", "to", "from", "with",
        "that", "which", "who", "here", "there", "item", "items"
    )

    private val NO_LEADING_SPACE_AFTER = setOf('(', '[', '{', '"', '\'', '\n', '\r')

    /**
     * Parses a final ASR utterance into an ordered sequence of text insertions and voice commands.
     */
    fun parse(utterance: String, enabled: Boolean = true): VoiceCommandParseResult {
        val trimmed = utterance.trim()
        if (trimmed.isEmpty()) {
            return VoiceCommandParseResult(
                rawUtterance = utterance,
                actions = emptyList(),
                triggeredCommands = emptyList()
            )
        }
        if (!enabled) {
            return VoiceCommandParseResult(
                rawUtterance = trimmed,
                actions = listOf(VoiceAction.InsertText(trimmed)),
                triggeredCommands = emptyList()
            )
        }

        val tokens = tokenizeWords(trimmed)
        if (tokens.isEmpty()) {
            return VoiceCommandParseResult(
                rawUtterance = trimmed,
                actions = listOf(VoiceAction.InsertText(trimmed)),
                triggeredCommands = emptyList()
            )
        }

        // First identify all valid command spans across the token list
        data class MatchedSpan(
            val startTokenIdx: Int,
            val endTokenIdx: Int,
            val spec: CommandPhraseSpec,
            val startChar: Int,
            val endChar: Int
        )

        val matchedSpans = ArrayList<MatchedSpan>()
        var idx = 0
        while (idx < tokens.size) {
            val prevSpanEndIdx = matchedSpans.lastOrNull()?.endTokenIdx ?: -1
            val match = findMatchingSpecAt(trimmed, tokens, idx, prevCommandEndIdx = prevSpanEndIdx)
            if (match != null) {
                val endIdx = idx + match.words.size - 1
                matchedSpans.add(
                    MatchedSpan(
                        startTokenIdx = idx,
                        endTokenIdx = endIdx,
                        spec = match,
                        startChar = tokens[idx].start,
                        endChar = tokens[endIdx].end
                    )
                )
                idx = endIdx + 1
            } else {
                idx++
            }
        }

        if (matchedSpans.isEmpty()) {
            return VoiceCommandParseResult(
                rawUtterance = trimmed,
                actions = listOf(VoiceAction.InsertText(trimmed)),
                triggeredCommands = emptyList()
            )
        }

        val actions = ArrayList<VoiceAction>(matchedSpans.size * 2 + 1)
        val triggered = ArrayList<VoiceCommandType>(matchedSpans.size)
        var cursor = 0
        var prevWasFormattingCmd = false

        for (span in matchedSpans) {
            // Text slice strictly before this command
            if (span.startChar > cursor) {
                val rawBefore = trimmed.substring(cursor, span.startChar)
                val cleanedBefore = cleanTextBeforeCommand(rawBefore)
                if (cleanedBefore.isNotEmpty()) {
                    actions.add(
                        VoiceAction.InsertText(
                            text = cleanedBefore,
                            capitalizeAfterCommand = prevWasFormattingCmd
                        )
                    )
                    prevWasFormattingCmd = false
                }
            }

            val phrase = trimmed.substring(span.startChar, span.endChar)
            actions.add(VoiceAction.ExecuteCommand(span.spec.type, phrase))
            triggered.add(span.spec.type)
            prevWasFormattingCmd = !span.spec.isDestructive

            // Advance past any punctuation & whitespace directly attached to the spoken command
            // (e.g. "New line." or "Bullet point, milk" -> skip the trailing "." or ", ")
            var nextCursor = span.endChar
            while (nextCursor < trimmed.length &&
                (trimmed[nextCursor] in COMMAND_ATTACHED_PUNCT || trimmed[nextCursor].isWhitespace())
            ) {
                nextCursor++
            }
            cursor = nextCursor
        }

        if (cursor < trimmed.length) {
            val tail = trimmed.substring(cursor).trim()
            if (tail.isNotEmpty()) {
                actions.add(
                    VoiceAction.InsertText(
                        text = tail,
                        capitalizeAfterCommand = prevWasFormattingCmd
                    )
                )
            }
        }

        return VoiceCommandParseResult(
            rawUtterance = trimmed,
            actions = actions,
            triggeredCommands = triggered
        )
    }

    /**
     * Executes a finalized ASR utterance against [buffer] and [utteranceHistory], applying
     * [vocabTransform] to spoken text segments and deterministic voice commands when [commandsEnabled].
     *
     * Returns a [VoiceExecutionOutcome] containing a [VoiceCommandUndoSnapshot] whenever a command
     * fires so the toolbar can display a 1-tap "Undo" chip to restore the exact literal words.
     */
    fun execute(
        buffer: VoiceTextBuffer,
        utteranceHistory: ArrayDeque<String>,
        rawUtterance: String,
        commandsEnabled: Boolean,
        vocabTransform: (String) -> String = { it },
        appendTrailingSpace: Boolean = false
    ): VoiceExecutionOutcome {
        val trimmed = rawUtterance.trim()
        if (trimmed.isEmpty()) {
            return VoiceExecutionOutcome(commandFired = false)
        }

        val initialBefore = buffer.textBeforeCursor(2)
        val initialNeedsSpace = needsLeadingSpace(initialBefore)
        val literalBase = vocabTransform(trimmed).trim()
        val literalCommit = buildString {
            if (initialNeedsSpace && literalBase.isNotEmpty()) append(' ')
            append(literalBase)
            if (appendTrailingSpace && literalBase.isNotEmpty()) append(' ')
        }

        val parsed = parse(trimmed, enabled = commandsEnabled)
        if (!parsed.hasCommands) {
            if (literalCommit.isNotEmpty()) {
                buffer.commitText(literalCommit)
                pushUtteranceHistory(utteranceHistory, literalCommit)
            }
            return VoiceExecutionOutcome(commandFired = false)
        }

        // Collapse inline clause cancellation: e.g. "Meet at five, scratch that" cancels "Meet at five"
        // within the same utterance without deleting an older dictated sentence!
        val collapsedActions = collapseInlineScratchActions(parsed.actions)

        val totalInserted = StringBuilder()
        val totalDeleted = StringBuilder()
        val restoredHistory = ArrayList<String>()
        var addedHistoryCount = 0
        var nothingToUndoMsg: String? = null

        for ((actionIndex, action) in collapsedActions.withIndex()) {
            when (action) {
                is VoiceAction.InsertText -> {
                    val transformed = vocabTransform(action.text).trim()
                    if (transformed.isEmpty()) continue
                    val textOut = if (action.capitalizeAfterCommand) {
                        capitalizeLeadingWordIfPlainLower(transformed)
                    } else {
                        transformed
                    }
                    val before = buffer.textBeforeCursor(2)
                    val prefix = if (needsLeadingSpace(before)) " " else ""
                    val isLastAction = actionIndex == collapsedActions.lastIndex
                    val suffix = if (appendTrailingSpace && isLastAction) " " else ""
                    val committed = prefix + textOut + suffix
                    buffer.commitText(committed)
                    totalInserted.append(committed)
                    pushUtteranceHistory(utteranceHistory, committed)
                    addedHistoryCount++
                }

                is VoiceAction.ExecuteCommand -> {
                    when (action.type) {
                        VoiceCommandType.NEW_LINE -> {
                            stripSingleTrailingAutoSpace(buffer, totalInserted, totalDeleted)
                            buffer.commitText("\n")
                            totalInserted.append("\n")
                        }

                        VoiceCommandType.NEW_PARAGRAPH -> {
                            stripSingleTrailingAutoSpace(buffer, totalInserted, totalDeleted)
                            buffer.commitText("\n\n")
                            totalInserted.append("\n\n")
                        }

                        VoiceCommandType.BULLET_POINT -> {
                            stripSingleTrailingAutoSpace(buffer, totalInserted, totalDeleted)
                            val before = buffer.textBeforeCursor(2)
                            // Avoid creating an extra blank line when cursor already sits right after '\n'
                            val bullet = if (before.endsWith("\n")) "• " else "\n• "
                            buffer.commitText(bullet)
                            totalInserted.append(bullet)
                        }

                        VoiceCommandType.SCRATCH_THAT -> {
                            val popped = deleteLastDictatedUtterance(buffer, utteranceHistory)
                            if (popped != null) {
                                totalDeleted.insert(0, popped)
                                restoredHistory.add(0, popped)
                            } else {
                                nothingToUndoMsg = "No recent dictation"
                            }
                        }

                        VoiceCommandType.DELETE_LAST_WORD -> {
                            val before = buffer.textBeforeCursor(96)
                            val delCount = BackspaceWordDeleter.countCharsToDeleteForWord(before)
                            if (delCount > 0 && delCount <= before.length) {
                                val deletedSlice = before.substring(before.length - delCount)
                                buffer.deleteBeforeCursor(delCount)
                                if (totalInserted.length >= delCount &&
                                    totalInserted.endsWith(deletedSlice)
                                ) {
                                    totalInserted.delete(totalInserted.length - delCount, totalInserted.length)
                                } else {
                                    totalDeleted.insert(0, deletedSlice)
                                }
                                trimHistoryTailAfterDeletion(utteranceHistory, deletedSlice)
                            }
                        }
                    }
                }
            }
        }

        val summaryLabel = parsed.triggeredCommands.last().label
        val snapshot = VoiceCommandUndoSnapshot(
            commandLabel = summaryLabel,
            insertedText = totalInserted.toString(),
            deletedText = totalDeleted.toString(),
            literalCommitText = literalCommit,
            restoredHistoryEntries = restoredHistory,
            addedHistoryEntriesCount = addedHistoryCount
        )
        return VoiceExecutionOutcome(
            commandFired = true,
            commandSummary = summaryLabel,
            undoSnapshot = snapshot,
            nothingToUndoMessage = nothingToUndoMsg
        )
    }

    /**
     * Reverts the effects of a previously executed voice command and commits the literal spoken
     * words instead (preserving the invariant: before + command + undo == before + literal).
     */
    fun undo(
        buffer: VoiceTextBuffer,
        utteranceHistory: ArrayDeque<String>,
        snapshot: VoiceCommandUndoSnapshot
    ): Boolean {
        if (snapshot.insertedText.isNotEmpty()) {
            val before = buffer.textBeforeCursor(snapshot.insertedText.length)
            if (before != snapshot.insertedText) {
                return false
            }
            buffer.deleteBeforeCursor(snapshot.insertedText.length)
        }

        repeat(snapshot.addedHistoryEntriesCount) {
            if (utteranceHistory.isNotEmpty()) {
                utteranceHistory.removeLast()
            }
        }

        val restoreText = snapshot.deletedText + snapshot.literalCommitText
        if (restoreText.isNotEmpty()) {
            buffer.commitText(restoreText)
        }
        for (entry in snapshot.restoredHistoryEntries) {
            pushUtteranceHistory(utteranceHistory, entry)
        }
        if (snapshot.literalCommitText.isNotEmpty()) {
            pushUtteranceHistory(utteranceHistory, snapshot.literalCommitText)
        }
        return true
    }

    /**
     * Handles inline `"<clause>, scratch that"` inside a single utterance: if a [VoiceAction.InsertText]
     * is immediately followed by [VoiceCommandType.SCRATCH_THAT], cancel that just-spoken clause cleanly
     * instead of deleting an older utterance from the editor.
     */
    private fun collapseInlineScratchActions(actions: List<VoiceAction>): List<VoiceAction> {
        val out = ArrayList<VoiceAction>(actions.size)
        for (action in actions) {
            if (action is VoiceAction.ExecuteCommand &&
                action.type == VoiceCommandType.SCRATCH_THAT &&
                out.isNotEmpty() &&
                out.last() is VoiceAction.InsertText
            ) {
                out.removeAt(out.lastIndex)
                continue
            }
            out.add(action)
        }
        return out
    }

    private fun stripSingleTrailingAutoSpace(
        buffer: VoiceTextBuffer,
        totalInserted: StringBuilder,
        totalDeleted: StringBuilder
    ) {
        val before = buffer.textBeforeCursor(2)
        if (before.endsWith(" ") && !before.endsWith("\n ") && !before.endsWith("• ")) {
            buffer.deleteBeforeCursor(1)
            if (totalInserted.endsWith(" ")) {
                totalInserted.deleteCharAt(totalInserted.length - 1)
            } else {
                totalDeleted.insert(0, " ")
            }
        }
    }

    private fun deleteLastDictatedUtterance(
        buffer: VoiceTextBuffer,
        utteranceHistory: ArrayDeque<String>
    ): String? {
        while (utteranceHistory.isNotEmpty()) {
            val last = utteranceHistory.last()
            if (last.isEmpty()) {
                utteranceHistory.removeLast()
                continue
            }
            val before = buffer.textBeforeCursor(last.length + 1)
            if (before.endsWith(last)) {
                buffer.deleteBeforeCursor(last.length)
                utteranceHistory.removeLast()
                return last
            }
            // Handle case where user or auto-spacer trimmed a single trailing space
            val lastTrimmedEnd = last.trimEnd(' ')
            if (lastTrimmedEnd.isNotEmpty() && before.endsWith(lastTrimmedEnd)) {
                buffer.deleteBeforeCursor(lastTrimmedEnd.length)
                utteranceHistory.removeLast()
                return lastTrimmedEnd
            }
            // Cursor moved away or text was manually edited -> don't delete unrelated text!
            return null
        }
        return null
    }

    private fun trimHistoryTailAfterDeletion(
        utteranceHistory: ArrayDeque<String>,
        deletedSlice: String
    ) {
        if (utteranceHistory.isEmpty() || deletedSlice.isEmpty()) return
        val last = utteranceHistory.last()
        if (last.endsWith(deletedSlice)) {
            utteranceHistory.removeLast()
            val remaining = last.substring(0, last.length - deletedSlice.length)
            if (remaining.isNotEmpty()) {
                utteranceHistory.addLast(remaining)
            }
        }
    }

    private fun pushUtteranceHistory(utteranceHistory: ArrayDeque<String>, committed: String) {
        utteranceHistory.addLast(committed)
        while (utteranceHistory.size > MAX_UTTERANCE_HISTORY) {
            utteranceHistory.removeFirst()
        }
    }

    private fun findMatchingSpecAt(
        text: String,
        tokens: List<WordToken>,
        startIdx: Int,
        prevCommandEndIdx: Int
    ): CommandPhraseSpec? {
        for (spec in COMMAND_SPECS) {
            val len = spec.words.size
            val endIdx = startIdx + len - 1
            if (endIdx >= tokens.size) continue

            var wordsMatch = true
            for (offset in 0 until len) {
                if (tokens[startIdx + offset].lower != spec.words[offset]) {
                    wordsMatch = false
                    break
                }
                if (offset > 0) {
                    val gap = text.substring(tokens[startIdx + offset - 1].end, tokens[startIdx + offset].start)
                    if (gap.any { !it.isWhitespace() }) {
                        wordsMatch = false
                        break
                    }
                }
            }
            if (!wordsMatch) continue

            if (isEligibleCommandPosition(text, tokens, startIdx, endIdx, spec, prevCommandEndIdx)) {
                return spec
            }
        }
        return null
    }

    private fun isEligibleCommandPosition(
        text: String,
        tokens: List<WordToken>,
        startIdx: Int,
        endIdx: Int,
        spec: CommandPhraseSpec,
        prevCommandEndIdx: Int
    ): Boolean {
        val isStandalone = startIdx == 0 && endIdx == tokens.lastIndex
        if (isStandalone) return true

        val gapBefore = if (startIdx == 0) "" else text.substring(tokens[startIdx - 1].end, tokens[startIdx].start)
        val gapAfter = if (endIdx == tokens.lastIndex) "" else text.substring(tokens[endIdx].end, tokens[endIdx + 1].start)

        val immediatelyAfterCommand = prevCommandEndIdx >= 0 && prevCommandEndIdx == startIdx - 1
        val hasDelimiterBefore = startIdx == 0 || immediatelyAfterCommand || gapBefore.any { it in DELIMITER_CHARS }
        val hasDelimiterAfter = endIdx == tokens.lastIndex || gapAfter.any { it in DELIMITER_CHARS }

        // Destructive commands ("scratch that", "undo last", "delete last word") only fire when
        // standalone or clearly bounded by clause/sentence delimiters (or trailing after a delimiter).
        if (spec.isDestructive) {
            return hasDelimiterBefore && hasDelimiterAfter
        }

        // Formatting commands ("new line", "new paragraph", "bullet point"):
        val prevWordLower = if (!hasDelimiterBefore && startIdx > 0) tokens[startIdx - 1].lower else null
        val nextWordLower = if (!hasDelimiterAfter && endIdx < tokens.lastIndex) tokens[endIdx + 1].lower else null

        if (prevWordLower != null && prevWordLower in PROSE_PRECEDERS) {
            return false
        }
        if (nextWordLower != null && nextWordLower in PROSE_FOLLOWERS) {
            return false
        }

        // Allow leading, trailing, or delimiter-preceded/followed phrases; reject bare mid-sentence prose
        val isLeading = startIdx == 0
        val isTrailing = endIdx == tokens.lastIndex
        return isLeading || isTrailing || hasDelimiterBefore || hasDelimiterAfter
    }

    private fun cleanTextBeforeCommand(raw: String): String {
        var s = raw.trimEnd()
        // Strip trailing clause comma/semicolon right before a voice command ("Hello, new line" -> "Hello")
        // while preserving sentence-ending punctuation (".", "!", "?", ":").
        while (s.isNotEmpty() && s.last() in CLAUSE_STRIP_BEFORE_CMD) {
            s = s.dropLast(1).trimEnd()
        }
        return s.trimStart()
    }

    private fun tokenizeWords(text: String): List<WordToken> {
        val list = ArrayList<WordToken>()
        var i = 0
        val n = text.length
        while (i < n) {
            if (isWordChar(text[i])) {
                val start = i
                i++
                while (i < n && (isWordChar(text[i]) || isInnerApostrophe(text, i))) {
                    i++
                }
                val raw = text.substring(start, i)
                list.add(WordToken(raw = raw, lower = raw.lowercase(), start = start, end = i))
            } else {
                i++
            }
        }
        return list
    }

    private fun isWordChar(ch: Char): Boolean = ch.isLetterOrDigit()

    private fun isInnerApostrophe(text: String, idx: Int): Boolean {
        val ch = text[idx]
        if (ch != '\'' && ch != '\u2019') return false
        return idx > 0 && idx + 1 < text.length && text[idx - 1].isLetter() && text[idx + 1].isLetter()
    }

    private fun needsLeadingSpace(textBeforeCursor: CharSequence?): Boolean {
        if (textBeforeCursor.isNullOrEmpty()) return false
        val last = textBeforeCursor[textBeforeCursor.length - 1]
        return !last.isWhitespace() && last !in NO_LEADING_SPACE_AFTER
    }

    private fun capitalizeLeadingWordIfPlainLower(text: String): String {
        if (text.isEmpty()) return text
        val first = text[0]
        if (!first.isLowerCase()) return text
        // Preserve intentional lowerCamelCase identifiers like "iPhone" or "qBittorrent"
        if (text.length >= 2 && text[1].isUpperCase()) return text
        return first.uppercaseChar() + text.substring(1)
    }

    const val MAX_UTTERANCE_HISTORY = 8
}
