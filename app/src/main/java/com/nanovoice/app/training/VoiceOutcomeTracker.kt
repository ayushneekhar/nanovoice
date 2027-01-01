package com.nanovoice.app.training

import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin word-level alignment and editor-span extraction utilities used by [VoiceOutcomeTracker]
 * to identify ASR misunderstandings and build `{heard, corrected}` diff pairs for fine-tuning.
 */
object VoiceTextDiff {

    private val WORD_TOKEN_REGEX = Regex("""[\p{L}\p{N}]+(?:['’\-][\p{L}\p{N}]+)*""")

    fun tokenizeWords(text: String): List<String> =
        WORD_TOKEN_REGEX.findAll(text).map { it.value }.toList()

    /**
     * Computes compact word-level diff pairs `{heard, corrected}` using optimal LCS alignment,
     * merging contiguous replaced hunks so multi-word splits/merges (e.g. `"tail scale"` -> `"Tailscale"`)
     * emit cleanly as a single `{heard: "tail scale", corrected: "Tailscale"}` entry.
     */
    fun computeWordDiffs(heardText: String, correctedText: String): List<WordDiffLog> {
        val a = tokenizeWords(heardText)
        val b = tokenizeWords(correctedText)
        if (a == b) return emptyList()
        if (a.isEmpty() && b.isEmpty()) return emptyList()
        if (a.isEmpty()) return listOf(WordDiffLog(heard = "", corrected = b.joinToString(" ")))
        if (b.isEmpty()) return listOf(WordDiffLog(heard = a.joinToString(" "), corrected = ""))

        val n = a.size
        val m = b.size
        // Guard against pathological huge editor buffers
        if (n * m > 40_000) {
            return listOf(WordDiffLog(heard = a.joinToString(" "), corrected = b.joinToString(" ")))
        }

        // Exact-match LCS DP table
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    max(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }

        // Collect matched index pairs (i, j) along the LCS
        val matches = ArrayList<Pair<Int, Int>>(min(n, m))
        var i = 0
        var j = 0
        while (i < n && j < m) {
            if (a[i] == b[j]) {
                matches.add(i to j)
                i++
                j++
            } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                i++
            } else {
                j++
            }
        }

        val diffs = ArrayList<WordDiffLog>()
        var prevA = 0
        var prevB = 0
        for ((mi, mj) in matches) {
            if (prevA < mi || prevB < mj) {
                diffs.add(
                    WordDiffLog(
                        heard = a.subList(prevA, mi).joinToString(" "),
                        corrected = b.subList(prevB, mj).joinToString(" ")
                    )
                )
            }
            prevA = mi + 1
            prevB = mj + 1
        }
        if (prevA < n || prevB < m) {
            diffs.add(
                WordDiffLog(
                    heard = a.subList(prevA, n).joinToString(" "),
                    corrected = b.subList(prevB, m).joinToString(" ")
                )
            )
        }
        return diffs
    }

    /**
     * Computes the fraction of original words that were deleted or replaced (in `[0f, 1f]`).
     * Uses case-insensitive word matching for deletion ratio so pure capitalization tweaks count as
     * partial edits rather than full deletions.
     */
    fun computeDeletedFraction(originalText: String, observedText: String): Float {
        val origWords = tokenizeWords(originalText).map { it.lowercase() }
        if (origWords.isEmpty()) return 0f
        val obsWords = tokenizeWords(observedText).map { it.lowercase() }
        if (obsWords.isEmpty()) return 1f

        val n = origWords.size
        val m = obsWords.size
        if (n * m > 40_000) {
            val commonPrefix = origWords.zip(obsWords).takeWhile { it.first == it.second }.size
            return (1f - commonPrefix.toFloat() / n.toFloat()).coerceIn(0f, 1f)
        }

        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (origWords[i] == obsWords[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    max(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }
        val keptWords = dp[0][0]
        return (1f - keptWords.toFloat() / n.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Relocates the just-dictated span inside the current editor text using surrounding context anchors.
     *
     * Protects against false positives when the user simply keeps typing *after* a cleanly accepted
     * dictated utterance (without deleting into the dictated text).
     */
    fun extractObservedSpan(
        originalInserted: String,
        contextBefore: String,
        contextAfter: String,
        currentEditorBefore: String,
        currentEditorAfter: String,
        userDeletedChars: Int
    ): String {
        val full = currentEditorBefore + currentEditorAfter
        val origTrimmed = originalInserted.trim()
        if (full.isEmpty()) return ""

        // 1. Anchor start right after contextBefore (searching from the end if repeated)
        val spanStart = if (contextBefore.isEmpty()) {
            0
        } else {
            val anchor = contextBefore.takeLast(min(contextBefore.length, ANCHOR_LEN))
            val idx = full.lastIndexOf(anchor)
            if (idx >= 0) {
                idx + anchor.length
            } else {
                // Fallback: try shorter suffix anchor in case an earlier part scrolled out of window
                val shortAnchor = contextBefore.takeLast(min(contextBefore.length, 8))
                val sIdx = if (shortAnchor.length >= 3) full.lastIndexOf(shortAnchor) else -1
                if (sIdx >= 0) sIdx + shortAnchor.length else 0
            }
        }.coerceIn(0, full.length)

        // 2. Anchor end right before contextAfter
        val spanEnd = if (contextAfter.isEmpty()) {
            full.length
        } else {
            val anchor = contextAfter.take(min(contextAfter.length, ANCHOR_LEN))
            val idx = full.indexOf(anchor, startIndex = spanStart)
            if (idx >= 0) idx else full.length
        }.coerceIn(spanStart, full.length)

        val extracted = full.substring(spanStart, spanEnd).trim()

        // If an editor has lost an anchor or the user inserted a prefix, don't
        // log the surrounding conversation as a correction to an intact utterance.
        if (userDeletedChars == 0 && origTrimmed.isNotEmpty()) {
            val start = extracted.indexOf(origTrimmed)
            if (start >= 0) {
                val end = start + origTrimmed.length
                val left = extracted.getOrNull(start - 1)
                val right = extracted.getOrNull(end)
                if ((left == null || left.isWhitespace() || left in PREFIX_DELIMITERS) &&
                    (right == null || right.isWhitespace() || right in CONTINUATION_DELIMITERS)
                ) return origTrimmed
            }
        }

        return extracted
    }

    private const val ANCHOR_LEN = 24
    private const val PREFIX_DELIMITERS = "([{\":,"
    private val CONTINUATION_DELIMITERS = setOf('.', ',', '!', '?', ';', ':', '\n', ')', ']', '"')
}

enum class VoiceOutcomeFinalizeReason {
    IDLE_TIMEOUT,
    NEXT_DICTATION,
    FIELD_CHANGE,
    SUBMIT
}

/**
 * Pure-Kotlin post-dictation "Misunderstood" outcome tracker (`voice_outcomes.jsonl`).
 *
 * Tracks the active dictated utterance span and classifies user behavior after ~20s idle,
 * next dictation, field change, or submit:
 * - `accepted_clean` (`asr_misunderstood = false`)
 * - `partial_edit` (`asr_misunderstood = true`) with word-level `word_diffs`
 * - `deleted_and_retyped` (`asr_misunderstood = true`) when >60% deleted & replaced
 * - `deleted_and_redictated` (`asr_misunderstood = true`) with linked `retry_utterance_id`
 * - `voice_command_undone` (`asr_misunderstood = true`) on 1-tap Undo chip tap
 * - `empty_or_no_speech` (`asr_misunderstood = true`) when speech energy was present but ASR returned empty
 *
 * Send detection: when the field becomes empty without matching user deletions (a chat app's
 * own Send button clears it, or a new message starts), the utterance is judged against the last
 * editor snapshot from [onEditorSnapshot] and never scored as `deleted_*` or linked as a retry.
 */
class VoiceOutcomeTracker(
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val scheduleIdleFinalize: ((delayMs: Long, token: Long) -> Unit)? = null,
    private val cancelIdleFinalize: (() -> Unit)? = null,
    private val onEmitOutcome: (VoiceOutcomeEvent) -> Unit
) {
    private data class ActiveUtterance(
        val utteranceId: String,
        val tsMs: Long,
        val rawAsrText: String,
        val finalInsertedText: String,
        val contextBefore: String,
        val contextAfter: String,
        val hadVoiceCommand: Boolean,
        var userDeletedChars: Int = 0,
        var userTypedChars: Int = 0,
        var deletedByScratchThat: Boolean = false,
        // Last known editor text around the cursor, and chars the user deleted since then.
        var snapshotBefore: String = "",
        var snapshotAfter: String = "",
        var deletedSinceSnapshot: Int = 0
    ) {
        /**
         * True when the field became empty without the user deleting that much text: the app
         * cleared it (chat Send button) or a new message started. Never a misunderstanding.
         */
        fun wasClearedExternally(): Boolean {
            if (deletedByScratchThat) return false
            val lastLen = snapshotBefore.length + snapshotAfter.length
            return lastLen > 0 && deletedSinceSnapshot < lastLen
        }
    }

    private var active: ActiveUtterance? = null
    private var idleToken: Long = 0L

    val activeUtteranceId: String? get() = active?.utteranceId

    /**
     * Registers a newly committed voice utterance for post-dictation observation.
     * If a previous utterance is still pending, resolves it first (linking `retry_utterance_id`
     * when the user deleted >60% of the previous utterance or ran `"scratch that"` right before re-dictating!).
     */
    fun onUtteranceInserted(
        utteranceId: String,
        rawAsrText: String,
        finalInsertedText: String,
        contextBefore: String,
        contextAfter: String,
        hadVoiceCommand: Boolean,
        editorBeforeForPrev: String = contextBefore,
        editorAfterForPrev: String = contextAfter,
        nowMs: Long = nowProvider()
    ) {
        if (active != null) {
            finalizeActive(
                currentEditorBefore = editorBeforeForPrev,
                currentEditorAfter = editorAfterForPrev,
                reason = VoiceOutcomeFinalizeReason.NEXT_DICTATION,
                nextUtteranceId = utteranceId,
                nextUtteranceText = finalInsertedText,
                nowMs = nowMs
            )
        }

        active = ActiveUtterance(
            utteranceId = utteranceId,
            tsMs = nowMs,
            rawAsrText = rawAsrText,
            finalInsertedText = finalInsertedText,
            contextBefore = contextBefore.takeLast(32),
            contextAfter = contextAfter.take(24),
            hadVoiceCommand = hadVoiceCommand,
            snapshotBefore = contextBefore + finalInsertedText,
            snapshotAfter = contextAfter
        )
        rescheduleIdleFinalize()
    }

    /**
     * Emits an immediate `empty_or_no_speech` outcome when speech audio energy was present
     * but the ASR decoder returned an empty transcript.
     */
    fun emitEmptyOrNoSpeech(
        utteranceId: String,
        speechDetectedByRms: Boolean,
        nowMs: Long = nowProvider()
    ) {
        onEmitOutcome(
            VoiceOutcomeEvent(
                utteranceId = utteranceId,
                tsMs = nowMs,
                outcome = TrainingSchema.OUTCOME_EMPTY_OR_NO_SPEECH,
                asrMisunderstood = speechDetectedByRms,
                userFinalText = "",
                wordDiffs = emptyList(),
                retryUtteranceId = null,
                latencyToOutcomeMs = 0L
            )
        )
    }

    /**
     * Called when the user taps the `↩ Undo` chip right after a false-positive voice command.
     */
    fun onVoiceCommandUndone(
        restoredLiteralText: String,
        nowMs: Long = nowProvider()
    ) {
        val cur = active ?: return
        cancelIdleFinalize?.invoke()
        active = null

        val cleanedRestored = restoredLiteralText.trim()
        val diffs = VoiceTextDiff.computeWordDiffs(cur.finalInsertedText.trim(), cleanedRestored)
        onEmitOutcome(
            VoiceOutcomeEvent(
                utteranceId = cur.utteranceId,
                tsMs = nowMs,
                outcome = TrainingSchema.OUTCOME_VOICE_COMMAND_UNDONE,
                asrMisunderstood = true,
                userFinalText = cleanedRestored,
                wordDiffs = diffs,
                retryUtteranceId = null,
                latencyToOutcomeMs = (nowMs - cur.tsMs).coerceAtLeast(0L)
            )
        )
    }

    fun onUserBackspace(deletedChars: Int = 1) {
        val cur = active ?: return
        val n = deletedChars.coerceAtLeast(1)
        cur.userDeletedChars += n
        cur.deletedSinceSnapshot += n
    }

    /**
     * Latest editor text around the cursor (IME `onUpdateSelection`). If the field just went
     * from text to empty without matching user deletions, the message was sent: the utterance
     * is finalized immediately from the last snapshot, so the next message can never be paired
     * with it.
     */
    fun onEditorSnapshot(
        currentEditorBefore: String,
        currentEditorAfter: String,
        nowMs: Long = nowProvider()
    ) {
        val cur = active ?: return
        if (currentEditorBefore.isEmpty() && currentEditorAfter.isEmpty()) {
            if (cur.wasClearedExternally()) {
                finalizeActive(
                    currentEditorBefore = "",
                    currentEditorAfter = "",
                    reason = VoiceOutcomeFinalizeReason.SUBMIT,
                    nowMs = nowMs
                )
                return
            }
        }
        cur.snapshotBefore = currentEditorBefore
        cur.snapshotAfter = currentEditorAfter
        cur.deletedSinceSnapshot = 0
    }

    fun onUserTyped(charsInserted: Int = 1) {
        val cur = active ?: return
        cur.userTypedChars += charsInserted.coerceAtLeast(1)
    }

    fun onScratchThatDeletedPrevious() {
        val cur = active ?: return
        cur.deletedByScratchThat = true
        cur.userDeletedChars += cur.finalInsertedText.length.coerceAtLeast(1)
    }

    fun onIdleTimerFired(
        token: Long,
        currentEditorBefore: String,
        currentEditorAfter: String,
        nowMs: Long = nowProvider()
    ) {
        if (token != idleToken) return
        finalizeActive(
            currentEditorBefore = currentEditorBefore,
            currentEditorAfter = currentEditorAfter,
            reason = VoiceOutcomeFinalizeReason.IDLE_TIMEOUT,
            nowMs = nowMs
        )
    }

    fun finalizeActive(
        currentEditorBefore: String,
        currentEditorAfter: String,
        reason: VoiceOutcomeFinalizeReason,
        nextUtteranceId: String? = null,
        nextUtteranceText: String? = null,
        nowMs: Long = nowProvider()
    ) {
        val cur = active ?: return
        cancelIdleFinalize?.invoke()
        active = null

        val latencyMs = (nowMs - cur.tsMs).coerceAtLeast(0L)
        val original = cur.finalInsertedText.trim()

        // Empty field without matching deletions: the user sent the message (app Send button,
        // Enter, field change) or started a new one. Judge what was sent, i.e. the last snapshot,
        // and never link the next utterance as a re-dictation.
        val sentExternally = currentEditorBefore.isEmpty() &&
            currentEditorAfter.isEmpty() &&
            cur.wasClearedExternally()
        val effectiveReason = if (sentExternally) VoiceOutcomeFinalizeReason.SUBMIT else reason
        val effectiveNextId = if (sentExternally) null else nextUtteranceId
        val editorBefore = if (sentExternally) cur.snapshotBefore else currentEditorBefore
        val editorAfter = if (sentExternally) cur.snapshotAfter else currentEditorAfter

        val observed = VoiceTextDiff.extractObservedSpan(
            originalInserted = original,
            contextBefore = cur.contextBefore,
            contextAfter = cur.contextAfter,
            currentEditorBefore = editorBefore,
            currentEditorAfter = editorAfter,
            userDeletedChars = cur.userDeletedChars
        )

        if (cur.deletedByScratchThat) {
            val isRedictate = effectiveReason == VoiceOutcomeFinalizeReason.NEXT_DICTATION && effectiveNextId != null
            val outcomeName = if (isRedictate) {
                TrainingSchema.OUTCOME_DELETED_AND_REDICTATED
            } else {
                TrainingSchema.OUTCOME_DELETED_AND_RETYPED
            }
            val effectiveFinal = if (isRedictate && observed.isEmpty() && !nextUtteranceText.isNullOrBlank()) {
                nextUtteranceText.trim()
            } else {
                observed
            }
            onEmitOutcome(
                VoiceOutcomeEvent(
                    utteranceId = cur.utteranceId,
                    tsMs = nowMs,
                    outcome = outcomeName,
                    asrMisunderstood = true,
                    userFinalText = effectiveFinal,
                    wordDiffs = VoiceTextDiff.computeWordDiffs(original, effectiveFinal),
                    retryUtteranceId = if (isRedictate) effectiveNextId else null,
                    latencyToOutcomeMs = latencyMs
                )
            )
            return
        }

        if (observed == original) {
            onEmitOutcome(
                VoiceOutcomeEvent(
                    utteranceId = cur.utteranceId,
                    tsMs = nowMs,
                    outcome = TrainingSchema.OUTCOME_ACCEPTED_CLEAN,
                    asrMisunderstood = false,
                    userFinalText = observed,
                    wordDiffs = emptyList(),
                    retryUtteranceId = null,
                    latencyToOutcomeMs = latencyMs
                )
            )
            return
        }

        val diffs = VoiceTextDiff.computeWordDiffs(original, observed)
        if (diffs.isEmpty()) {
            onEmitOutcome(
                VoiceOutcomeEvent(
                    utteranceId = cur.utteranceId,
                    tsMs = nowMs,
                    outcome = TrainingSchema.OUTCOME_ACCEPTED_CLEAN,
                    asrMisunderstood = false,
                    userFinalText = observed,
                    wordDiffs = emptyList(),
                    retryUtteranceId = null,
                    latencyToOutcomeMs = latencyMs
                )
            )
            return
        }

        val deletedFrac = VoiceTextDiff.computeDeletedFraction(original, observed)
        val isHeavyDelete = deletedFrac > HEAVY_DELETE_THRESHOLD

        if (isHeavyDelete) {
            val isRedictate = effectiveReason == VoiceOutcomeFinalizeReason.NEXT_DICTATION && effectiveNextId != null
            val outcomeName = if (isRedictate) {
                TrainingSchema.OUTCOME_DELETED_AND_REDICTATED
            } else {
                TrainingSchema.OUTCOME_DELETED_AND_RETYPED
            }
            val effectiveFinal = if (isRedictate && observed.isEmpty() && !nextUtteranceText.isNullOrBlank()) {
                nextUtteranceText.trim()
            } else {
                observed
            }
            val effectiveDiffs = if (effectiveFinal == observed) diffs else VoiceTextDiff.computeWordDiffs(original, effectiveFinal)
            onEmitOutcome(
                VoiceOutcomeEvent(
                    utteranceId = cur.utteranceId,
                    tsMs = nowMs,
                    outcome = outcomeName,
                    asrMisunderstood = true,
                    userFinalText = effectiveFinal,
                    wordDiffs = effectiveDiffs,
                    retryUtteranceId = if (isRedictate) effectiveNextId else null,
                    latencyToOutcomeMs = latencyMs
                )
            )
        } else {
            onEmitOutcome(
                VoiceOutcomeEvent(
                    utteranceId = cur.utteranceId,
                    tsMs = nowMs,
                    outcome = TrainingSchema.OUTCOME_PARTIAL_EDIT,
                    asrMisunderstood = true,
                    userFinalText = observed,
                    wordDiffs = diffs,
                    retryUtteranceId = null,
                    latencyToOutcomeMs = latencyMs
                )
            )
        }
    }

    /** After an editor switch, the current connection already belongs to the new field. */
    fun finishFromSnapshot() {
        val cur = active ?: return
        finalizeActive(cur.snapshotBefore, cur.snapshotAfter, VoiceOutcomeFinalizeReason.FIELD_CHANGE)
    }

    fun discardActive() {
        cancelIdleFinalize?.invoke()
        active = null
    }

    private fun rescheduleIdleFinalize() {
        cancelIdleFinalize?.invoke()
        val nextToken = ++idleToken
        scheduleIdleFinalize?.invoke(idleTimeoutMs, nextToken)
    }

    companion object {
        const val DEFAULT_IDLE_TIMEOUT_MS = 20_000L
        const val HEAVY_DELETE_THRESHOLD = 0.60f
    }
}
