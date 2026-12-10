package com.nanovoice.app.ime

import kotlin.math.abs

/**
 * Records a single in-session autocorrection so that returning the cursor to an earlier word
 * in the sentence can surface a 1-tap revert chip in the prediction bar (SwiftKey-style).
 */
data class AutocorrectRecord(
    val originalWord: String,
    val committedWord: String,
    val previousWord: String?,
    val approxStartOffset: Int,
    val timestampMs: Long
)

/**
 * Bounded in-session autocorrect memory and reverted-word suppression store.
 * Cleared on input field change / [NanoVoiceImeService.onFinishInput].
 * Pure Kotlin (zero Android dependencies) for deterministic JVM unit testing.
 */
class AutocorrectHistory(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private val records = ArrayDeque<AutocorrectRecord>(maxEntries)
    private val suppressedWords = HashSet<String>()

    val size: Int get() = records.size

    fun record(
        originalWord: String,
        committedWord: String,
        previousWord: String? = null,
        approxStartOffset: Int = -1,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        if (originalWord.isEmpty() || committedWord.isEmpty()) return
        if (originalWord == committedWord) return

        if (records.size >= maxEntries) {
            records.removeFirst()
        }
        records.addLast(
            AutocorrectRecord(
                originalWord = originalWord,
                committedWord = committedWord,
                previousWord = previousWord?.trim()?.lowercase()?.ifEmpty { null },
                approxStartOffset = approxStartOffset,
                timestampMs = timestampMs
            )
        )
    }

    /**
     * Marks [word] as explicitly reverted by the user in this input session so re-typing or
     * pressing Space immediately after undo/revert will never re-autocorrect it.
     */
    fun suppressWordInSession(word: String) {
        val cleaned = word.trim().lowercase()
        if (cleaned.isNotEmpty()) {
            suppressedWords.add(cleaned)
        }
    }

    fun isSuppressedInSession(word: String): Boolean {
        val cleaned = word.trim().lowercase()
        return cleaned.isNotEmpty() && cleaned in suppressedWords
    }

    /**
     * Finds the best matching autocorrection record when the cursor returns to [currentWord].
     *
     * Matches `committedWord` case-insensitively and disambiguates duplicate occurrences using
     * [wordStartOffset] proximity and [previousWord] context.
     */
    fun findMatch(
        currentWord: String,
        previousWord: String? = null,
        wordStartOffset: Int = -1
    ): AutocorrectRecord? {
        if (currentWord.isEmpty() || records.isEmpty()) return null
        val normPrev = previousWord?.trim()?.lowercase()?.ifEmpty { null }

        var bestRecord: AutocorrectRecord? = null
        var bestScore = Int.MIN_VALUE

        // Iterate newest-to-oldest so ties prefer the most recent autocorrection
        for (i in records.size - 1 downTo 0) {
            val rec = records[i]
            if (!rec.committedWord.equals(currentWord, ignoreCase = true)) continue
            if (rec.originalWord == currentWord) continue

            val hasBothOffsets = wordStartOffset >= 0 && rec.approxStartOffset >= 0
            val offsetDelta = if (hasBothOffsets) abs(wordStartOffset - rec.approxStartOffset) else -1
            val prevMatches = (normPrev != null && rec.previousWord != null && normPrev == rec.previousWord) ||
                (normPrev == null && rec.previousWord == null)

            // Reject clearly unrelated occurrences of a common word elsewhere in the paragraph
            if (hasBothOffsets && offsetDelta > MAX_UNCONFIRMED_OFFSET_DELTA && !prevMatches) {
                continue
            }

            var score = 0
            if (hasBothOffsets) {
                score += when {
                    offsetDelta == 0 -> 100
                    offsetDelta <= 4 -> 85
                    offsetDelta <= MAX_UNCONFIRMED_OFFSET_DELTA -> 65
                    offsetDelta <= 40 -> 35
                    else -> 15
                }
            } else {
                score += 30
            }
            if (prevMatches) {
                score += if (normPrev != null) 50 else 25
            }
            if (rec.committedWord == currentWord) {
                score += 5
            }
            // Small recency tie-breaker
            score += i

            if (score > bestScore) {
                bestScore = score
                bestRecord = rec
            }
        }
        return bestRecord
    }

    fun remove(record: AutocorrectRecord) {
        records.remove(record)
    }

    fun removeMostRecent(originalWord: String, committedWord: String) {
        for (i in records.size - 1 downTo 0) {
            val rec = records[i]
            if (rec.originalWord == originalWord && rec.committedWord == committedWord) {
                records.removeAt(i)
                return
            }
        }
    }

    fun clear() {
        records.clear()
        suppressedWords.clear()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 30
        private const val MAX_UNCONFIRMED_OFFSET_DELTA = 12
    }
}
