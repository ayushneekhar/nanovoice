package com.nanovoice.app.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.nanovoice.app.keyboard.clipboard.ClipboardHistoryStore

/**
 * Pure-Kotlin input-field policy derived from [EditorInfo.inputType] and [EditorInfo.imeOptions].
 *
 * Guarantees:
 * - Password fields (text or numeric) strictly disable composing, predictions, autocorrect, and learning.
 * - Incognito fields (`IME_FLAG_NO_PERSONALIZED_LEARNING`) disable learning while keeping typing functional.
 * - Email and Phone/Number fields keep predictions and personal learning ENABLED while disabling
 *   auto-apply autocorrect (and avoiding composing spans on numeric/phone editors that dislike them).
 */
data class FieldInputPolicy(
    val isPasswordField: Boolean = false,
    val isIncognitoField: Boolean = false,
    val isEmailField: Boolean = false,
    val isPhoneOrNumberField: Boolean = false,
    val isUriField: Boolean = false,
    val isFilterField: Boolean = false,
    val hasNoSuggestionsFlag: Boolean = false,
    val isAutoSpaceEligibleField: Boolean = true
) {
    val allowLearning: Boolean
        get() = !isPasswordField && !isIncognitoField

    val allowPredictions: Boolean
        get() = !isPasswordField

    val allowComposing: Boolean
        get() = !isPasswordField

    /**
     * Numeric, phone, and URI editors often reject or glitch on IME composing spans (e.g. single-digit
     * OTP boxes or DigitsKeyListener). Tracking the token in [WordComposer] with `attachedToIc = false`
     * while committing characters directly preserves native field behavior AND full prediction/learning.
     */
    val useIcComposingSpan: Boolean
        get() = !isPasswordField && !isPhoneOrNumberField && !isUriField

    val allowAutoApplyAutocorrect: Boolean
        get() = !isPasswordField &&
            !isEmailField &&
            !isPhoneOrNumberField &&
            !isUriField &&
            !isFilterField &&
            !hasNoSuggestionsFlag

    val appendTrailingSpaceOnSuggestionTap: Boolean
        get() = !isEmailField && !isPhoneOrNumberField && !isUriField

    val preferStructuredTokens: Boolean
        get() = isEmailField || isPhoneOrNumberField

    companion object {
        val DEFAULT = FieldInputPolicy()

        fun fromEditorInfo(info: EditorInfo?): FieldInputPolicy {
            if (info == null) return DEFAULT
            return fromInputType(info.inputType, info.imeOptions)
        }

        fun fromInputType(inputType: Int, imeOptions: Int = 0): FieldInputPolicy {
            val cls = inputType and InputType.TYPE_MASK_CLASS
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            val flags = inputType and InputType.TYPE_MASK_FLAGS

            val isPassword = when (cls) {
                InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else -> false
            }
            val isIncognito = (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
            val isEmail = cls == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                )
            val isPhoneOrNumber = cls == InputType.TYPE_CLASS_PHONE ||
                (cls == InputType.TYPE_CLASS_NUMBER && !isPassword)
            val isUri = cls == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_URI
            val isFilter = cls == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_FILTER
            val noSuggestions = cls == InputType.TYPE_CLASS_TEXT &&
                (flags and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0

            return FieldInputPolicy(
                isPasswordField = isPassword,
                isIncognitoField = isIncognito,
                isEmailField = isEmail,
                isPhoneOrNumberField = isPhoneOrNumber,
                isUriField = isUri,
                isFilterField = isFilter,
                hasNoSuggestionsFlag = noSuggestions,
                isAutoSpaceEligibleField = PunctuationAutoSpacer.isInputTypeEligible(inputType)
            )
        }
    }
}

/**
 * Pure-Kotlin lifecycle state machine for Android 11+ Inline Autofill (e.g. SMS OTP chips)
 * ensuring suggestions arriving while the keyboard is already open or across `restarting=true`
 * transitions are never spuriously dropped.
 */
class InlineAutofillLifecycle<T> {
    var generation: Int = 0
        private set
    var pendingResponse: T? = null
        private set
    var hasRenderedViews: Boolean = false
        private set

    /**
     * Called on [NanoVoiceImeService.onFinishInputView].
     * When `finishingInput == false`, the IME is restarting input on the same/updated view while
     * staying open — active and in-flight inline autofill chips MUST be preserved!
     */
    fun onFinishInputView(finishingInput: Boolean): Boolean {
        if (!finishingInput) return false
        clear()
        return true
    }

    fun onFinishInput(): Boolean {
        clear()
        return true
    }

    /**
     * Called on [NanoVoiceImeService.onStartInput].
     * Only clears state when starting a brand-new input connection (`restarting == false`).
     */
    fun onStartInput(restarting: Boolean): Boolean {
        if (restarting) return false
        clear()
        return true
    }

    /**
     * Records an incoming response. Returns the generation token to render immediately if [barReady]
     * is true, or `-1` if buffered until the bar is created / attached.
     */
    fun onResponseReceived(response: T, isEmpty: Boolean, barReady: Boolean): Int {
        if (!barReady) {
            pendingResponse = if (isEmpty) null else response
            return -1
        }
        pendingResponse = null
        return beginRender(isEmpty)
    }

    /**
     * Consumes any buffered response once the toolbar exists. Returns `(response, generation)` or null.
     */
    fun consumePending(): Pair<T, Int>? {
        val pending = pendingResponse ?: return null
        pendingResponse = null
        return pending to beginRender(isEmpty = false)
    }

    fun beginRender(isEmpty: Boolean): Int {
        generation++
        hasRenderedViews = false
        return generation
    }

    fun canApplyInflatedChip(chipGeneration: Int): Boolean = chipGeneration == generation

    fun markChipRendered(chipGeneration: Int): Boolean {
        if (chipGeneration != generation) return false
        hasRenderedViews = true
        return true
    }

    fun onClearedByUserTyping() {
        hasRenderedViews = false
    }

    fun clear() {
        generation++
        pendingResponse = null
        hasRenderedViews = false
    }
}

/**
 * Pure-Kotlin state machine governing live clipboard capture, retry scheduling, sensitive OTP
 * handling, and quick-paste pill re-evaluation across open-keyboard copies and field transitions.
 */
class QuickClipboardState(
    private val textTtlMs: Long = DEFAULT_TEXT_TTL_MS,
    private val sensitiveTtlMs: Long = DEFAULT_SENSITIVE_TTL_MS
) {
    sealed class QuickClipCandidate {
        data object None : QuickClipCandidate()
        data class SensitiveText(val text: String, val signature: String, val timestampMs: Long) : QuickClipCandidate()
        data class RegularText(val text: String, val signature: String, val timestampMs: Long) : QuickClipCandidate()
    }

    data class CaptureOutcome(
        val captured: Boolean,
        val shouldPersistToHistory: Boolean = false,
        val persistTimestampMs: Long = 0L,
        val shouldEvaluateQuickChip: Boolean = false,
        val allowDuringComposing: Boolean = false,
        val clearStaleInlineAutofill: Boolean = false,
        val isNewLiveCopy: Boolean = false
    )

    var pendingClipChangeWhileHidden: Boolean = false
    var hasCompletedInitialClipSync: Boolean = false
        private set

    var lastCapturedClipText: String? = null
        private set
    var lastCapturedClipTimeMs: Long = 0L
        private set
    var lastCapturedClipSignature: String? = null
        private set

    var transientSensitiveClipText: String? = null
        private set
    var transientSensitiveClipTimeMs: Long = 0L
        private set
    var transientSensitiveClipSignature: String? = null
        private set

    var dismissedQuickClipSignature: String? = null

    fun onPrimaryClipChanged(isInputViewShown: Boolean) {
        if (!isInputViewShown) {
            pendingClipChangeWhileHidden = true
        }
    }

    fun onClipUnreadable() {
        pendingClipChangeWhileHidden = true
    }

    fun onTextClipObserved(
        text: String,
        clipTimestampMs: Long,
        isSensitive: Boolean,
        alreadyInStore: Boolean,
        showQuickChip: Boolean,
        fromListener: Boolean,
        nowMs: Long
    ): CaptureOutcome {
        val wasPending = pendingClipChangeWhileHidden
        pendingClipChangeWhileHidden = false

        val signature = ClipboardHistoryStore.buildClipSignature(clipTimestampMs, text, isSensitive)

        if (isSensitive) {
            val isNewObservation = signature != transientSensitiveClipSignature
            val observedLive = fromListener || wasPending || (hasCompletedInitialClipSync && isNewObservation)
            if (fromListener && signature == dismissedQuickClipSignature) {
                // Explicit user re-copy (e.g. OS returning clipTimestampMs == 0) must re-surface the pill
                dismissedQuickClipSignature = null
            }
            val isFresh = ClipboardHistoryStore.isClipFresh(
                clipTimestampMs = clipTimestampMs,
                nowMs = nowMs,
                maxAgeMs = sensitiveTtlMs,
                observedLiveChange = observedLive
            )
            val effectiveTimeMs = resolveEffectiveTimeMs(clipTimestampMs, nowMs, observedLive)
            hasCompletedInitialClipSync = true

            if (isFresh && signature != dismissedQuickClipSignature) {
                if (isNewObservation || transientSensitiveClipText == null) {
                    transientSensitiveClipText = text
                    transientSensitiveClipTimeMs = effectiveTimeMs
                    transientSensitiveClipSignature = signature
                }
                return CaptureOutcome(
                    captured = true,
                    shouldPersistToHistory = false,
                    shouldEvaluateQuickChip = showQuickChip,
                    allowDuringComposing = fromListener || wasPending,
                    clearStaleInlineAutofill = fromListener && isNewObservation,
                    isNewLiveCopy = fromListener || wasPending
                )
            }
            return CaptureOutcome(captured = true)
        }

        val isSameAsLastInMemory = signature == lastCapturedClipSignature
        if (fromListener && signature == dismissedQuickClipSignature) {
            dismissedQuickClipSignature = null
        }

        if (isSameAsLastInMemory && !fromListener && !wasPending) {
            hasCompletedInitialClipSync = true
            val isFresh = ClipboardHistoryStore.isClipFresh(
                clipTimestampMs = lastCapturedClipTimeMs,
                nowMs = nowMs,
                maxAgeMs = textTtlMs,
                observedLiveChange = false
            )
            return CaptureOutcome(
                captured = true,
                shouldEvaluateQuickChip = showQuickChip && isFresh
            )
        }

        val detectedChangeWithoutTimestamp = clipTimestampMs <= 0L &&
            hasCompletedInitialClipSync &&
            !alreadyInStore &&
            text != lastCapturedClipText
        val observedLive = fromListener || wasPending || detectedChangeWithoutTimestamp
        val effectiveTimeMs = resolveEffectiveTimeMs(clipTimestampMs, nowMs, observedLive)
        val isFresh = ClipboardHistoryStore.isClipFresh(
            clipTimestampMs = clipTimestampMs,
            nowMs = nowMs,
            maxAgeMs = textTtlMs,
            observedLiveChange = observedLive
        )

        if (!isSameAsLastInMemory || observedLive) {
            clearSensitive(markExpired = false)
        }

        val isNewObservation = !isSameAsLastInMemory || observedLive
        lastCapturedClipText = text
        lastCapturedClipSignature = signature
        lastCapturedClipTimeMs = effectiveTimeMs
        hasCompletedInitialClipSync = true

        return CaptureOutcome(
            captured = true,
            shouldPersistToHistory = !alreadyInStore || observedLive,
            persistTimestampMs = if (effectiveTimeMs > 0L) effectiveTimeMs else nowMs,
            shouldEvaluateQuickChip = showQuickChip && isFresh,
            allowDuringComposing = fromListener || wasPending,
            clearStaleInlineAutofill = fromListener && isNewObservation && isFresh,
            isNewLiveCopy = fromListener || wasPending
        )
    }

    fun selectBestTextCandidate(
        nowMs: Long,
        isPasswordField: Boolean
    ): QuickClipCandidate {
        val sensitiveText = transientSensitiveClipText
        val sensitiveSig = transientSensitiveClipSignature
        val sensitiveAge = nowMs - transientSensitiveClipTimeMs
        val sensitiveEligible = !sensitiveText.isNullOrEmpty() &&
            sensitiveSig != null &&
            sensitiveSig != dismissedQuickClipSignature &&
            sensitiveAge in 0..sensitiveTtlMs
        if (!sensitiveEligible && sensitiveText != null && sensitiveAge > sensitiveTtlMs) {
            clearSensitive(markExpired = true)
        }

        val regularText = lastCapturedClipText
        val regularSig = lastCapturedClipSignature
        val regularAge = nowMs - lastCapturedClipTimeMs
        val regularEligible = !isPasswordField &&
            !regularText.isNullOrEmpty() &&
            regularSig != null &&
            regularSig != dismissedQuickClipSignature &&
            regularAge in 0..textTtlMs

        val sTime = if (sensitiveEligible) transientSensitiveClipTimeMs else Long.MIN_VALUE
        val rTime = if (regularEligible) lastCapturedClipTimeMs else Long.MIN_VALUE

        return when {
            sTime == Long.MIN_VALUE && rTime == Long.MIN_VALUE -> QuickClipCandidate.None
            sTime >= rTime && sensitiveText != null && sensitiveSig != null ->
                QuickClipCandidate.SensitiveText(sensitiveText, sensitiveSig, transientSensitiveClipTimeMs)
            regularText != null && regularSig != null ->
                QuickClipCandidate.RegularText(regularText, regularSig, lastCapturedClipTimeMs)
            else -> QuickClipCandidate.None
        }
    }

    fun markConsumed(pastedText: String) {
        if (transientSensitiveClipText != null && transientSensitiveClipText == pastedText) {
            dismissedQuickClipSignature = transientSensitiveClipSignature
            clearSensitive(markExpired = false)
        } else if (lastCapturedClipText == pastedText) {
            dismissedQuickClipSignature = lastCapturedClipSignature
        }
    }

    fun dismissSensitive() {
        dismissedQuickClipSignature = transientSensitiveClipSignature
        clearSensitive(markExpired = false)
    }

    fun dismissRegular() {
        dismissedQuickClipSignature = lastCapturedClipSignature
    }

    fun clearSensitive(markExpired: Boolean) {
        if (markExpired && transientSensitiveClipSignature != null) {
            dismissedQuickClipSignature = transientSensitiveClipSignature
        }
        transientSensitiveClipText = null
        transientSensitiveClipTimeMs = 0L
        transientSensitiveClipSignature = null
    }

    private fun resolveEffectiveTimeMs(
        clipTimestampMs: Long,
        nowMs: Long,
        observedLiveChange: Boolean
    ): Long {
        if (clipTimestampMs > 0L) {
            return if (clipTimestampMs > nowMs) nowMs else clipTimestampMs
        }
        return if (observedLiveChange) nowMs else 0L
    }

    companion object {
        const val DEFAULT_TEXT_TTL_MS = 120_000L
        const val DEFAULT_SENSITIVE_TTL_MS = 60_000L
        val RETRY_DELAYS_MS = longArrayOf(150L, 300L, 550L, 900L)

        fun nextRetryDelayMs(attempt: Int): Long? = RETRY_DELAYS_MS.getOrNull(attempt)
    }
}
