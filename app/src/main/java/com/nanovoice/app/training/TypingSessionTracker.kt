package com.nanovoice.app.training

import java.util.UUID
import kotlin.math.roundToInt

/**
 * Per-keystroke normalized tap coordinates passed from `SwiftKeyKeyboardView` into the IME.
 * - `nx`, `ny`: normalized `[0, 1]` touch coordinates within the keyboard view.
 * - `dx`, `dy`: offset relative to the pressed key's center, normalized by key width/height.
 */
data class TapKeyMetrics(
    val nx: Float,
    val ny: Float,
    val dx: Float,
    val dy: Float,
    val eventTimeMs: Long
)

/**
 * Pure-Kotlin state machine tracking Stream A (`typing_events.jsonl`) word lifecycles:
 * - Distinguishes clean typing (`is_typo_or_correction = false`) from typos/corrections
 *   (`is_typo_or_correction = true`).
 * - Captures per-keystroke thumb coordinates (`tap_points`), compact `keystroke_trace` with `<BS>`
 *   mid-word / post-commit edits, downsampled max-32 `swipe_path`, top-3 scored `candidates`,
 *   up to 2 preceding `prev_words`, and immediate post-commit ground-truth corrections (~10s window).
 * - Zero Android dependencies for deterministic JVM unit testing.
 */
class TypingSessionTracker(
    private val correctionWindowMs: Long = DEFAULT_CORRECTION_WINDOW_MS,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val scheduleIdleFlush: ((delayMs: Long, token: Long) -> Unit)? = null,
    private val cancelIdleFlush: (() -> Unit)? = null,
    private val onEmit: (TypingLogEvent) -> Unit
) {
    private data class PendingWord(
        val tsMs: Long,
        val sessionId: String,
        val appPkg: String,
        val orientation: String,
        val kbW: Int,
        val kbH: Int,
        var eventType: String,
        var isTypoOrCorrection: Boolean,
        val inputMethod: String,
        val rawTyped: String,
        val keystrokeTrace: StringBuilder,
        val committedWord: String,
        var finalWord: String,
        val autocorrectApplied: Boolean,
        var autocorrectReverted: Boolean,
        val candidates: List<CandidateScoreLog>,
        val prevWords: List<String>,
        val tapPoints: List<TapPointLog>,
        val swipePath: List<SwipePointLog>,
        var awaitingCorrection: Boolean = false
    ) {
        fun toEvent(): TypingLogEvent = TypingLogEvent(
            schemaVersion = TrainingSchema.SCHEMA_VERSION,
            tsMs = tsMs,
            sessionId = sessionId,
            appPkg = appPkg,
            orientation = orientation,
            kbW = kbW,
            kbH = kbH,
            eventType = eventType,
            isTypoOrCorrection = isTypoOrCorrection,
            inputMethod = inputMethod,
            rawTyped = rawTyped,
            keystrokeTrace = keystrokeTrace.toString(),
            committedWord = committedWord,
            finalWord = finalWord,
            autocorrectApplied = autocorrectApplied,
            autocorrectReverted = autocorrectReverted,
            candidates = candidates,
            prevWords = prevWords,
            tapPoints = tapPoints,
            swipePath = swipePath
        )
    }

    private var sessionId: String = newSessionId()
    private var appPkg: String = ""
    private var orientation: String = "portrait"
    private var kbW: Int = 0
    private var kbH: Int = 0
    private var loggingAllowed: Boolean = false

    // Active word being composed
    private val activeKeystrokeTrace = StringBuilder(32)
    private val activeTapPoints = ArrayList<TapPointLog>(24)
    private var activeHadMidWordBackspace: Boolean = false
    private var lastTapEventTimeMs: Long = 0L

    // Most recently committed word awaiting ~10s confirmation / correction
    private var pending: PendingWord? = null
    private var idleFlushToken: Long = 0L

    val isLoggingAllowed: Boolean get() = loggingAllowed
    val currentSessionId: String get() = sessionId

    fun startSession(
        appPkg: String,
        orientation: String,
        kbW: Int,
        kbH: Int,
        loggingAllowed: Boolean,
        generateNewSessionId: Boolean = true
    ) {
        if (generateNewSessionId) {
            flushPending()
            clearActiveWordBuffers()
            sessionId = newSessionId()
        }
        this.appPkg = appPkg
        this.orientation = orientation
        this.kbW = kbW
        this.kbH = kbH
        this.loggingAllowed = loggingAllowed
        if (!loggingAllowed) {
            discardAll()
        }
    }

    fun updateKeyboardMetrics(orientation: String, kbW: Int, kbH: Int) {
        this.orientation = orientation
        this.kbW = kbW
        this.kbH = kbH
    }

    fun setLoggingAllowed(allowed: Boolean) {
        this.loggingAllowed = allowed
        if (!allowed) {
            discardAll()
        }
    }

    /**
     * Records a single character typed into the active composing word.
     */
    fun onWordCharTyped(
        text: String,
        tapMetrics: TapKeyMetrics? = null,
        nowMs: Long = nowProvider()
    ) {
        if (!loggingAllowed || text.isEmpty()) return

        // If a previous committed word wasn't being corrected (or its window expired), finalize it now
        val p = pending
        if (p != null) {
            if (!p.awaitingCorrection || (nowMs - p.tsMs) > correctionWindowMs) {
                flushPending()
            }
        }

        activeKeystrokeTrace.append(text)
        if (tapMetrics != null) {
            val dtMs = if (lastTapEventTimeMs > 0L && tapMetrics.eventTimeMs >= lastTapEventTimeMs) {
                (tapMetrics.eventTimeMs - lastTapEventTimeMs).coerceAtMost(60_000L)
            } else {
                0L
            }
            lastTapEventTimeMs = tapMetrics.eventTimeMs
            activeTapPoints.add(
                TapPointLog(
                    ch = text,
                    nx = round4(tapMetrics.nx.coerceIn(0f, 1f)),
                    ny = round4(tapMetrics.ny.coerceIn(0f, 1f)),
                    dx = round4(tapMetrics.dx.coerceIn(-3f, 3f)),
                    dy = round4(tapMetrics.dy.coerceIn(-3f, 3f)),
                    dtMs = dtMs
                )
            )
        }
    }

    /**
     * Records a backspace inside the active composing word (mid-word self-correction).
     */
    fun onMidWordBackspace(nowMs: Long = nowProvider()) {
        if (!loggingAllowed) return
        activeKeystrokeTrace.append("<BS>")
        activeHadMidWordBackspace = true
        lastTapEventTimeMs = nowMs
    }

    /**
     * Records a backspace after a word was already committed (trailing space deletion or
     * deleting back into the previously committed word).
     */
    fun onPostCommitBackspace(isWholeWordDelete: Boolean = false, nowMs: Long = nowProvider()) {
        if (!loggingAllowed) return
        val p = pending ?: return
        if ((nowMs - p.tsMs) > correctionWindowMs) {
            flushPending()
            return
        }
        p.awaitingCorrection = true
        p.keystrokeTrace.append(if (isWholeWordDelete) "<BS_WORD>" else "<BS>")
        rescheduleIdleFlush()
    }

    /**
     * Called when user taps Backspace immediately after an autocorrection to undo it.
     */
    fun onAutocorrectRevertedByBackspace(
        originalWord: String,
        correctedWord: String,
        prevWords: List<String> = emptyList(),
        nowMs: Long = nowProvider()
    ) {
        if (!loggingAllowed) return
        clearActiveWordBuffers()

        val p = pending
        if (p != null && p.committedWord.equals(correctedWord, ignoreCase = true)) {
            p.autocorrectReverted = true
            p.eventType = TrainingSchema.EVENT_AUTOCORRECT_REVERTED
            p.isTypoOrCorrection = true
            p.finalWord = originalWord
            p.awaitingCorrection = true
            p.keystrokeTrace.append("<BS>")
            rescheduleIdleFlush()
            return
        }

        flushPending()
        pending = PendingWord(
            tsMs = nowMs,
            sessionId = sessionId,
            appPkg = appPkg,
            orientation = orientation,
            kbW = kbW,
            kbH = kbH,
            eventType = TrainingSchema.EVENT_AUTOCORRECT_REVERTED,
            isTypoOrCorrection = true,
            inputMethod = TrainingSchema.INPUT_TAP,
            rawTyped = originalWord,
            keystrokeTrace = StringBuilder(originalWord).append("<BS>"),
            committedWord = correctedWord,
            finalWord = originalWord,
            autocorrectApplied = true,
            autocorrectReverted = true,
            candidates = emptyList(),
            prevWords = prevWords.takeLast(2),
            tapPoints = emptyList(),
            swipePath = emptyList(),
            awaitingCorrection = true
        )
        rescheduleIdleFlush()
    }

    /**
     * Called when user taps the left-slot revert chip after returning to an autocorrected word.
     */
    fun onAutocorrectRevertedByChip(
        originalWord: String,
        correctedWord: String,
        prevWords: List<String> = emptyList(),
        nowMs: Long = nowProvider()
    ) {
        if (!loggingAllowed) return
        clearActiveWordBuffers()

        val p = pending
        if (p != null && p.committedWord.equals(correctedWord, ignoreCase = true)) {
            p.autocorrectReverted = true
            p.eventType = TrainingSchema.EVENT_AUTOCORRECT_REVERTED
            p.isTypoOrCorrection = true
            p.finalWord = originalWord
            p.awaitingCorrection = false
            flushPending()
            return
        }

        flushPending()
        onEmit(
            TypingLogEvent(
                tsMs = nowMs,
                sessionId = sessionId,
                appPkg = appPkg,
                orientation = orientation,
                kbW = kbW,
                kbH = kbH,
                eventType = TrainingSchema.EVENT_AUTOCORRECT_REVERTED,
                isTypoOrCorrection = true,
                inputMethod = TrainingSchema.INPUT_SUGGESTION,
                rawTyped = originalWord,
                keystrokeTrace = originalWord,
                committedWord = correctedWord,
                finalWord = originalWord,
                autocorrectApplied = true,
                autocorrectReverted = true,
                candidates = emptyList(),
                prevWords = prevWords.takeLast(2)
            )
        )
    }

    /**
     * Called when an actively composed tap word is committed via Space, punctuation, or Enter.
     */
    fun onTapWordCommitted(
        rawTyped: String,
        committedWord: String,
        autocorrectApplied: Boolean,
        candidates: List<CandidateScoreLog>,
        prevWords: List<String>,
        nowMs: Long = nowProvider()
    ) {
        if (!loggingAllowed || (rawTyped.isEmpty() && committedWord.isEmpty())) {
            clearActiveWordBuffers()
            return
        }

        val traceStr = if (activeKeystrokeTrace.isNotEmpty()) activeKeystrokeTrace.toString() else rawTyped
        val tapsSnapshot = activeTapPoints.toList()
        val hadMidBs = activeHadMidWordBackspace
        clearActiveWordBuffers()

        // Check if this commit resolves a pending word currently undergoing immediate post-commit correction
        val p = pending
        if (p != null && p.awaitingCorrection && (nowMs - p.tsMs) <= correctionWindowMs) {
            resolvePendingCorrectionLocked(
                p = p,
                replacementWord = committedWord,
                extraTrace = traceStr
            )
            return
        }

        flushPending()

        val eventType = when {
            autocorrectApplied -> TrainingSchema.EVENT_AUTOCORRECT_ACCEPTED
            hadMidBs -> TrainingSchema.EVENT_TYPO_SELF_CORRECTED
            else -> TrainingSchema.EVENT_CLEAN_WORD
        }
        val isCorrection = autocorrectApplied || hadMidBs

        pending = PendingWord(
            tsMs = nowMs,
            sessionId = sessionId,
            appPkg = appPkg,
            orientation = orientation,
            kbW = kbW,
            kbH = kbH,
            eventType = eventType,
            isTypoOrCorrection = isCorrection,
            inputMethod = TrainingSchema.INPUT_TAP,
            rawTyped = rawTyped,
            keystrokeTrace = StringBuilder(traceStr),
            committedWord = committedWord,
            finalWord = committedWord,
            autocorrectApplied = autocorrectApplied,
            autocorrectReverted = false,
            candidates = candidates.take(3),
            prevWords = prevWords.takeLast(2),
            tapPoints = tapsSnapshot,
            swipePath = emptyList(),
            awaitingCorrection = false
        )
        rescheduleIdleFlush()
    }

    /**
     * Called when a user selects a prediction bar suggestion chip (word completion, typo pick,
     * verbatim left slot, or next-word prediction).
     */
    fun onSuggestionSelected(
        rawTyped: String,
        selectedWord: String,
        candidates: List<CandidateScoreLog>,
        prevWords: List<String>,
        wasNextWordPrediction: Boolean,
        nowMs: Long = nowProvider()
    ) {
        if (!loggingAllowed || selectedWord.isEmpty()) {
            clearActiveWordBuffers()
            return
        }

        val traceStr = if (activeKeystrokeTrace.isNotEmpty()) activeKeystrokeTrace.toString() else rawTyped
        val tapsSnapshot = activeTapPoints.toList()
        val hadMidBs = activeHadMidWordBackspace
        clearActiveWordBuffers()

        val p = pending
        if (p != null && p.awaitingCorrection && (nowMs - p.tsMs) <= correctionWindowMs) {
            resolvePendingCorrectionLocked(
                p = p,
                replacementWord = selectedWord,
                extraTrace = traceStr
            )
            return
        }

        flushPending()

        val isTypoOrCorrection = when {
            wasNextWordPrediction -> false
            hadMidBs -> true
            rawTyped.isNotEmpty() && !selectedWord.equals(rawTyped, ignoreCase = false) -> true
            else -> false
        }

        pending = PendingWord(
            tsMs = nowMs,
            sessionId = sessionId,
            appPkg = appPkg,
            orientation = orientation,
            kbW = kbW,
            kbH = kbH,
            eventType = TrainingSchema.EVENT_SUGGESTION_SELECTED,
            isTypoOrCorrection = isTypoOrCorrection,
            inputMethod = TrainingSchema.INPUT_SUGGESTION,
            rawTyped = rawTyped,
            keystrokeTrace = StringBuilder(traceStr),
            committedWord = selectedWord,
            finalWord = selectedWord,
            autocorrectApplied = false,
            autocorrectReverted = false,
            candidates = candidates.take(3),
            prevWords = prevWords.takeLast(2),
            tapPoints = tapsSnapshot,
            swipePath = emptyList(),
            awaitingCorrection = false
        )
        rescheduleIdleFlush()
    }

    /**
     * Called when a Swipe-to-Type word is decoded and committed.
     */
    fun onSwipeCommitted(
        committedWord: String,
        candidates: List<CandidateScoreLog>,
        rawSwipePath: List<SwipePointLog>,
        prevWords: List<String>,
        nowMs: Long = nowProvider()
    ) {
        if (!loggingAllowed || committedWord.isEmpty()) {
            clearActiveWordBuffers()
            return
        }
        clearActiveWordBuffers()

        val p = pending
        if (p != null && p.awaitingCorrection && (nowMs - p.tsMs) <= correctionWindowMs) {
            resolvePendingCorrectionLocked(
                p = p,
                replacementWord = committedWord,
                extraTrace = "<SWIPE:$committedWord>"
            )
            return
        }

        flushPending()

        val downsampled = downsampleSwipePath(rawSwipePath, MAX_SWIPE_POINTS)
        pending = PendingWord(
            tsMs = nowMs,
            sessionId = sessionId,
            appPkg = appPkg,
            orientation = orientation,
            kbW = kbW,
            kbH = kbH,
            eventType = TrainingSchema.EVENT_SWIPE_ACCEPTED,
            isTypoOrCorrection = false,
            inputMethod = TrainingSchema.INPUT_SWIPE,
            rawTyped = "",
            keystrokeTrace = StringBuilder(),
            committedWord = committedWord,
            finalWord = committedWord,
            autocorrectApplied = false,
            autocorrectReverted = false,
            candidates = candidates.take(3),
            prevWords = prevWords.takeLast(2),
            tapPoints = emptyList(),
            swipePath = downsampled,
            awaitingCorrection = false
        )
        rescheduleIdleFlush()
    }

    /**
     * Called when the user swaps a just-swiped word with candidate #2 or #3 in the prediction bar.
     */
    fun onSwipeCandidateSwapped(newWord: String, nowMs: Long = nowProvider()) {
        if (!loggingAllowed || newWord.isEmpty()) return
        val p = pending ?: return
        if (p.inputMethod != TrainingSchema.INPUT_SWIPE) return
        if ((nowMs - p.tsMs) > correctionWindowMs) {
            flushPending()
            return
        }
        p.finalWord = newWord
        p.eventType = TrainingSchema.EVENT_SWIPE_CORRECTED
        p.isTypoOrCorrection = true
        p.awaitingCorrection = false
        rescheduleIdleFlush()
    }

    /**
     * Called when the user presses Backspace immediately after a swiped word (1-tap swipe delete).
     */
    fun onSwipeDeletedByBackspace(nowMs: Long = nowProvider()) {
        if (!loggingAllowed) return
        val p = pending ?: return
        if (p.inputMethod != TrainingSchema.INPUT_SWIPE) return
        if ((nowMs - p.tsMs) > correctionWindowMs) {
            flushPending()
            return
        }
        p.eventType = TrainingSchema.EVENT_SWIPE_CORRECTED
        p.isTypoOrCorrection = true
        p.finalWord = ""
        p.awaitingCorrection = true
        p.keystrokeTrace.append("<BS_SWIPE>")
        rescheduleIdleFlush()
    }

    /**
     * Called when a prefix-triggered text snippet is expanded.
     */
    fun onSnippetExpanded(
        triggerToken: String,
        expandedText: String,
        prevWords: List<String>,
        nowMs: Long = nowProvider()
    ) {
        if (!loggingAllowed || expandedText.isEmpty()) {
            clearActiveWordBuffers()
            return
        }
        clearActiveWordBuffers()
        flushPending()
        onEmit(
            TypingLogEvent(
                tsMs = nowMs,
                sessionId = sessionId,
                appPkg = appPkg,
                orientation = orientation,
                kbW = kbW,
                kbH = kbH,
                eventType = TrainingSchema.EVENT_SUGGESTION_SELECTED,
                isTypoOrCorrection = false,
                inputMethod = TrainingSchema.INPUT_SNIPPET,
                rawTyped = triggerToken,
                keystrokeTrace = triggerToken,
                committedWord = expandedText,
                finalWord = expandedText,
                autocorrectApplied = false,
                autocorrectReverted = false,
                candidates = emptyList(),
                prevWords = prevWords.takeLast(2)
            )
        )
    }

    fun onIdleFlushTimerFired(token: Long) {
        if (token == idleFlushToken) {
            flushPending()
        }
    }

    /**
     * Flushes any pending word immediately (called on field change, Enter/Submit, voice start, or idle timer).
     */
    fun flushPending() {
        cancelIdleFlush?.invoke()
        val p = pending ?: return
        pending = null
        if (loggingAllowed) {
            onEmit(p.toEvent())
        }
    }

    /**
     * Drops active composing buffers without emitting (e.g. cursor jumped away or word cleared).
     */
    fun clearActiveWordBuffers() {
        activeKeystrokeTrace.setLength(0)
        activeTapPoints.clear()
        activeHadMidWordBackspace = false
        lastTapEventTimeMs = 0L
    }

    private fun discardAll() {
        cancelIdleFlush?.invoke()
        pending = null
        clearActiveWordBuffers()
    }

    private fun resolvePendingCorrectionLocked(
        p: PendingWord,
        replacementWord: String,
        extraTrace: String
    ) {
        cancelIdleFlush?.invoke()
        pending = null

        if (extraTrace.isNotEmpty()) {
            p.keystrokeTrace.append(extraTrace)
        }
        p.finalWord = replacementWord
        p.awaitingCorrection = false

        when {
            p.autocorrectReverted -> {
                p.eventType = TrainingSchema.EVENT_AUTOCORRECT_REVERTED
                p.isTypoOrCorrection = true
            }
            p.inputMethod == TrainingSchema.INPUT_SWIPE -> {
                p.eventType = TrainingSchema.EVENT_SWIPE_CORRECTED
                p.isTypoOrCorrection = true
            }
            p.autocorrectApplied && replacementWord.equals(p.rawTyped, ignoreCase = true) -> {
                p.autocorrectReverted = true
                p.eventType = TrainingSchema.EVENT_AUTOCORRECT_REVERTED
                p.isTypoOrCorrection = true
            }
            else -> {
                p.eventType = TrainingSchema.EVENT_TYPO_SELF_CORRECTED
                p.isTypoOrCorrection = true
            }
        }
        if (loggingAllowed) {
            onEmit(p.toEvent())
        }
    }

    private fun rescheduleIdleFlush() {
        cancelIdleFlush?.invoke()
        val nextToken = ++idleFlushToken
        scheduleIdleFlush?.invoke(correctionWindowMs, nextToken)
    }

    companion object {
        const val DEFAULT_CORRECTION_WINDOW_MS = 10_000L
        const val MAX_SWIPE_POINTS = 32

        fun newSessionId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

        /**
         * Downsamples a normalized swipe path to at most [maxPoints] (default 32),
         * always preserving exact start and end points and clamping `[nx, ny]` into `[0, 1]`.
         */
        fun downsampleSwipePath(
            points: List<SwipePointLog>,
            maxPoints: Int = MAX_SWIPE_POINTS
        ): List<SwipePointLog> {
            if (points.isEmpty() || maxPoints <= 0) return emptyList()
            val normalized = points.map { pt ->
                SwipePointLog(
                    nx = round4(pt.nx.coerceIn(0f, 1f)),
                    ny = round4(pt.ny.coerceIn(0f, 1f)),
                    dtMs = pt.dtMs.coerceAtLeast(0L)
                )
            }
            if (normalized.size <= maxPoints) return normalized
            if (maxPoints == 1) return listOf(normalized.first())

            val out = ArrayList<SwipePointLog>(maxPoints)
            val lastIdx = normalized.lastIndex
            for (i in 0 until maxPoints) {
                val srcIdx = ((i.toDouble() * lastIdx.toDouble()) / (maxPoints - 1).toDouble())
                    .roundToInt()
                    .coerceIn(0, lastIdx)
                out.add(normalized[srcIdx])
            }
            return out
        }

        private fun round4(v: Float): Float = (v * 10_000f).roundToInt() / 10_000f
    }
}
