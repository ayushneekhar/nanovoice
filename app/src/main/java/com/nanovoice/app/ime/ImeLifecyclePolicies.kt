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
    val isTextPasswordField: Boolean = false,
    val isNumericPasswordField: Boolean = false,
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

            val isTextPassword = cls == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                )
            val isNumericPassword = cls == InputType.TYPE_CLASS_NUMBER &&
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            val isPassword = isTextPassword || isNumericPassword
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
                isTextPasswordField = isTextPassword,
                isNumericPasswordField = isNumericPassword,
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
 * Pure-Kotlin lifecycle state machine for Android 11+ Inline Autofill (Bitwarden logins & payment
 * cards, Passkeys, SMS OTP chips) ensuring suggestions arriving while the keyboard is open,
 * while hidden (e.g. returning from Bitwarden biometric unlock), or across `restarting=true` /
 * rapid same-app iframe focus transitions are never spuriously dropped.
 */
class InlineAutofillLifecycle<T> {
    var generation: Int = 0
        private set
    var pendingResponse: T? = null
        private set
    var hasRenderedViews: Boolean = false
        private set
    var activePackageName: String? = null
        private set
    var lastResponsePackageName: String? = null
        private set
    var lastResponseTimeMs: Long = 0L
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
     * - Never clears when `restarting == true`.
     * - When `restarting == false`, preserves a freshly buffered response (e.g. Bitwarden
     *   returning card datasets right after biometric unlock while the IME window was hidden)
     *   or a response that arrived moments ago for the exact same app package (e.g. Chrome /
     *   WebView payment-card iframe refocus).
     */
    fun onStartInput(
        restarting: Boolean,
        packageName: String? = null,
        nowMs: Long = 0L
    ): Boolean {
        if (!packageName.isNullOrEmpty()) {
            activePackageName = packageName
        }
        if (restarting) return false

        val sameApp = packageName != null &&
            lastResponsePackageName != null &&
            packageName == lastResponsePackageName
        val hasFreshPending = pendingResponse != null &&
            (lastResponsePackageName == null || sameApp || packageName == null) &&
            (nowMs <= 0L || lastResponseTimeMs <= 0L || (nowMs - lastResponseTimeMs) in 0L..PENDING_UNLOCK_PRESERVE_MS)
        if (hasFreshPending) {
            return false
        }

        val hasFreshSameAppResponse = hasRenderedViews &&
            sameApp &&
            nowMs > 0L &&
            lastResponseTimeMs > 0L &&
            (nowMs - lastResponseTimeMs) in 0L..SAME_APP_REFOCUS_PRESERVE_MS
        if (hasFreshSameAppResponse) {
            return false
        }

        clear()
        return true
    }

    /**
     * Records an incoming response. Returns the generation token to render immediately if [barReady]
     * is true (toolbar exists AND input view is shown), or `-1` if buffered until the keyboard
     * becomes visible.
     */
    fun onResponseReceived(
        response: T,
        isEmpty: Boolean,
        barReady: Boolean,
        packageName: String? = activePackageName,
        nowMs: Long = 0L
    ): Int {
        if (isEmpty) {
            pendingResponse = null
            lastResponsePackageName = null
            lastResponseTimeMs = 0L
            return if (barReady) beginRender(isEmpty = true) else -1
        }
        lastResponsePackageName = packageName ?: activePackageName
        lastResponseTimeMs = nowMs
        if (!barReady) {
            pendingResponse = response
            return -1
        }
        pendingResponse = null
        return beginRender(isEmpty = false)
    }

    /**
     * Consumes any buffered response once the toolbar is visible. Returns `(response, generation)` or null.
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
        pendingResponse = null
        lastResponseTimeMs = 0L
    }

    fun clear() {
        generation++
        pendingResponse = null
        hasRenderedViews = false
        lastResponsePackageName = null
        lastResponseTimeMs = 0L
    }

    companion object {
        /** Grace window for Bitwarden unlock -> app resume delivering a response before onStartInput. */
        const val PENDING_UNLOCK_PRESERVE_MS = 3_000L
        /** Grace window for payment-card iframe refocus within the same app package. */
        const val SAME_APP_REFOCUS_PRESERVE_MS = 1_200L
    }
}

/**
 * Pure-Kotlin state machine governing live clipboard capture, retry scheduling, sensitive OTP
 * handling, automatic SMS/notification OTP detection, and quick-paste pill re-evaluation across
 * open-keyboard copies and field transitions.
 */
class QuickClipboardState(
    private val textTtlMs: Long = DEFAULT_TEXT_TTL_MS,
    private val sensitiveTtlMs: Long = DEFAULT_SENSITIVE_TTL_MS,
    private val otpTtlMs: Long = DEFAULT_OTP_TTL_MS
) {
    sealed class QuickClipCandidate {
        data object None : QuickClipCandidate()
        data class DetectedOtp(val code: String, val sourceKey: String, val timestampMs: Long) : QuickClipCandidate()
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

    var detectedOtpCode: String? = null
        private set
    var detectedOtpSourceKey: String? = null
        private set
    var detectedOtpTimeMs: Long = 0L
        private set

    private val dismissedOtpSourceKeys = LinkedHashSet<String>()
    private var lastConsumedOtpCode: String? = null
    private var lastConsumedOtpTimeMs: Long = 0L

    var dismissedQuickClipSignature: String? = null

    fun onPrimaryClipChanged(isInputViewShown: Boolean) {
        if (!isInputViewShown) {
            pendingClipChangeWhileHidden = true
        }
    }

    fun onClipUnreadable() {
        pendingClipChangeWhileHidden = true
    }

    /**
     * Records an automatically detected SMS or notification OTP without persisting it to disk.
     * Returns `true` if this OTP is fresh and not previously consumed/dismissed, meaning the
     * toolbar should immediately surface the centered OTP paste pill.
     */
    fun onDetectedOtp(
        code: String,
        sourceKey: String,
        timestampMs: Long,
        nowMs: Long
    ): Boolean {
        val cleaned = code.trim()
        if (cleaned.isEmpty()) return false
        if (sourceKey in dismissedOtpSourceKeys) return false

        val effectiveTs = if (timestampMs > 0L) {
            if (timestampMs > nowMs) nowMs else timestampMs
        } else {
            nowMs
        }
        val ageMs = nowMs - effectiveTs
        if (ageMs !in -5_000L..otpTtlMs) return false

        // Prevent re-surfacing the exact same OTP code from a secondary source (e.g. inbox scan
        // after broadcast, or notification after SMS) if the user already pasted/dismissed it.
        if (lastConsumedOtpCode == cleaned &&
            (nowMs - lastConsumedOtpTimeMs) in 0L..otpTtlMs
        ) {
            rememberDismissedOtpKey(sourceKey)
            return false
        }

        if (detectedOtpCode == cleaned && detectedOtpSourceKey == sourceKey) {
            return true
        }

        detectedOtpCode = cleaned
        detectedOtpSourceKey = sourceKey
        detectedOtpTimeMs = effectiveTs
        return true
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
        isPasswordField: Boolean,
        isTextPasswordField: Boolean = isPasswordField
    ): QuickClipCandidate {
        val otpCode = detectedOtpCode
        val otpSource = detectedOtpSourceKey
        val otpAge = nowMs - detectedOtpTimeMs
        // Allow detected SMS/notification OTP on normal fields AND numeric PIN/OTP fields,
        // skipping only text-password fields (login passwords).
        val otpEligible = !isTextPasswordField &&
            !otpCode.isNullOrEmpty() &&
            otpSource != null &&
            otpSource !in dismissedOtpSourceKeys &&
            otpAge in -5_000L..otpTtlMs
        if (!otpEligible && otpCode != null && otpAge > otpTtlMs) {
            clearDetectedOtp(markDismissed = true, nowMs = nowMs)
        }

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

        val oTime = if (otpEligible) detectedOtpTimeMs else Long.MIN_VALUE
        val sTime = if (sensitiveEligible) transientSensitiveClipTimeMs else Long.MIN_VALUE
        val rTime = if (regularEligible) lastCapturedClipTimeMs else Long.MIN_VALUE

        val bestTime = maxOf(oTime, maxOf(sTime, rTime))
        return when {
            bestTime == Long.MIN_VALUE -> QuickClipCandidate.None
            bestTime == oTime && otpCode != null && otpSource != null ->
                QuickClipCandidate.DetectedOtp(otpCode, otpSource, detectedOtpTimeMs)
            bestTime == sTime && sensitiveText != null && sensitiveSig != null ->
                QuickClipCandidate.SensitiveText(sensitiveText, sensitiveSig, transientSensitiveClipTimeMs)
            regularText != null && regularSig != null ->
                QuickClipCandidate.RegularText(regularText, regularSig, lastCapturedClipTimeMs)
            else -> QuickClipCandidate.None
        }
    }

    fun markConsumed(pastedText: String, nowMs: Long = System.currentTimeMillis()) {
        if (detectedOtpCode != null && detectedOtpCode == pastedText) {
            clearDetectedOtp(markDismissed = true, nowMs = nowMs)
        }
        if (transientSensitiveClipText != null && transientSensitiveClipText == pastedText) {
            dismissedQuickClipSignature = transientSensitiveClipSignature
            clearSensitive(markExpired = false)
        } else if (lastCapturedClipText == pastedText) {
            dismissedQuickClipSignature = lastCapturedClipSignature
        }
    }

    fun dismissOtp(nowMs: Long = System.currentTimeMillis()) {
        clearDetectedOtp(markDismissed = true, nowMs = nowMs)
    }

    fun dismissSensitive() {
        dismissedQuickClipSignature = transientSensitiveClipSignature
        clearSensitive(markExpired = false)
    }

    fun dismissRegular() {
        dismissedQuickClipSignature = lastCapturedClipSignature
    }

    fun clearDetectedOtp(markDismissed: Boolean, nowMs: Long = System.currentTimeMillis()) {
        if (markDismissed) {
            detectedOtpSourceKey?.let { rememberDismissedOtpKey(it) }
            detectedOtpCode?.let { code ->
                lastConsumedOtpCode = code
                lastConsumedOtpTimeMs = nowMs
            }
        }
        detectedOtpCode = null
        detectedOtpSourceKey = null
        detectedOtpTimeMs = 0L
    }

    fun clearSensitive(markExpired: Boolean) {
        if (markExpired && transientSensitiveClipSignature != null) {
            dismissedQuickClipSignature = transientSensitiveClipSignature
        }
        transientSensitiveClipText = null
        transientSensitiveClipTimeMs = 0L
        transientSensitiveClipSignature = null
    }

    private fun rememberDismissedOtpKey(key: String) {
        dismissedOtpSourceKeys.add(key)
        while (dismissedOtpSourceKeys.size > 32) {
            val first = dismissedOtpSourceKeys.firstOrNull() ?: break
            dismissedOtpSourceKeys.remove(first)
        }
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
        const val DEFAULT_OTP_TTL_MS = 300_000L
        val RETRY_DELAYS_MS = longArrayOf(150L, 300L, 550L, 900L)

        fun nextRetryDelayMs(attempt: Int): Long? = RETRY_DELAYS_MS.getOrNull(attempt)
    }
}
