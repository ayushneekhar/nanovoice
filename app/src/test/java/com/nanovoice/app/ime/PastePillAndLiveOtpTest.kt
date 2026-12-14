package com.nanovoice.app.ime

import com.nanovoice.app.ime.panels.PredictionToolbarView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PastePillAndLiveOtpTest {

    // -------------------------------------------------------------------------
    // Bug 1: Horizontal centering of quick clipboard paste pill
    // -------------------------------------------------------------------------

    @Test
    fun `short, sensitive, screenshot, and long text paste pills are strictly centered in strip`() {
        val stripWidthPx = 1080
        // Symmetric 46dp side gutters at 3x density = 138px on both left and right
        val sideGutterPx = (
            PredictionToolbarView.STRIP_HORIZONTAL_PADDING_DP +
                PredictionToolbarView.STRIP_SIDE_BUTTON_WIDTH_DP +
                PredictionToolbarView.STRIP_SIDE_BUTTON_GAP_DP
            ) * 3
        val rowPadPx = PredictionToolbarView.QUICK_CLIP_ROW_HORIZONTAL_PADDING_DP * 3
        // Pill chrome for text pill: paddingStart(10dp) + dismissMarginStart(2dp) + dismiss(28dp) + paddingEnd(3dp) = 43dp
        val textChromePx = 43 * 3
        // Pill chrome for image pill: paddingStart(5dp) + thumb(20dp) + thumbMarginEnd(5dp) + dismiss(30dp) + paddingEnd(3dp) = 63dp
        val imageChromePx = 63 * 3

        val cases = listOf(
            // Short OTP text ("Paste: 482910")
            210 to textChromePx,
            // Sensitive masked pill ("Paste ••••")
            195 to textChromePx,
            // Screenshot thumbnail pill ("Paste")
            110 to imageChromePx,
            // Long URL/sentence that must ellipsize cleanly within maxPillWidth
            1800 to textChromePx
        )

        for ((desiredLabelW, chromePx) in cases) {
            val placement = PredictionToolbarView.computeQuickClipHorizontalPlacement(
                stripWidthPx = stripWidthPx,
                desiredLabelWidthPx = desiredLabelW,
                fixedPillChromePx = chromePx,
                sideGutterPx = sideGutterPx,
                rowHorizontalPaddingPx = rowPadPx
            )
            val leftMargin = placement.pillLeftInStrip
            val rightMargin = stripWidthPx - placement.pillRightInStrip
            assertTrue(
                "Expected pill to be centered horizontally (left=$leftMargin, right=$rightMargin, placement=$placement)",
                abs(leftMargin - rightMargin) <= 1
            )
            assertTrue(
                "Pill must fit inside centerContainer with row padding",
                placement.pillLeftInStrip >= sideGutterPx + rowPadPx &&
                    placement.pillRightInStrip <= stripWidthPx - sideGutterPx - rowPadPx
            )
            if (desiredLabelW <= placement.maxLabelWidth) {
                assertEquals(
                    "Short pill must wrap tightly around label + chrome with zero slack",
                    desiredLabelW + chromePx,
                    placement.pillWidth
                )
            } else {
                assertEquals(
                    "Long label must cap cleanly to maxLabelWidth so inner dismiss button is never clipped",
                    placement.maxLabelWidth,
                    placement.labelWidth
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // Bug 2a: Android Inline Autofill (SMS OTP) lifecycle while keyboard is open
    // -------------------------------------------------------------------------

    @Test
    fun `inline autofill renders live OTP while keyboard is open and survives restarting=true`() {
        val lifecycle = InlineAutofillLifecycle<String>()

        // 1. Focus moves to OTP box while keyboard is already open; response arrives immediately
        val gen1 = lifecycle.onResponseReceived(response = "OTP-482910", isEmpty = false, barReady = true)
        assertTrue(gen1 > 0)
        assertTrue(lifecycle.canApplyInflatedChip(gen1))

        // 2. Compose/WebView triggers restartInput (onFinishInputView(false) + onStartInput(restarting=true))
        //    BEFORE or AFTER async chip inflation completes -> MUST NOT clear or invalidate gen1!
        assertFalse(lifecycle.onFinishInputView(finishingInput = false))
        assertFalse(lifecycle.onStartInput(restarting = true))
        assertTrue(
            "In-flight OTP chip inflation must survive restarting=true while keyboard remains open",
            lifecycle.canApplyInflatedChip(gen1)
        )
        assertTrue(lifecycle.markChipRendered(gen1))
        assertTrue(lifecycle.hasRenderedViews)

        // 3. New live OTP response supersedes old one cleanly while keyboard is still open
        val gen2 = lifecycle.onResponseReceived(response = "OTP-991122", isEmpty = false, barReady = true)
        assertTrue(gen2 > gen1)
        assertFalse("Old generation callback must be ignored", lifecycle.canApplyInflatedChip(gen1))
        assertTrue(lifecycle.canApplyInflatedChip(gen2))
        assertTrue(lifecycle.markChipRendered(gen2))

        // 4. Switching to a brand-new field (finishingInput=true, restarting=false) DOES clear old chips
        assertTrue(lifecycle.onFinishInputView(finishingInput = true))
        assertFalse(lifecycle.hasRenderedViews)
        assertTrue(lifecycle.onStartInput(restarting = false))

        // 5. Response arriving before topBar creation is buffered and consumed when bar becomes ready
        val bufferedGen = lifecycle.onResponseReceived(response = "OTP-554433", isEmpty = false, barReady = false)
        assertEquals(-1, bufferedGen)
        val consumed = lifecycle.consumePending()
        assertNotNull(consumed)
        assertEquals("OTP-554433", consumed!!.first)
        assertTrue(lifecycle.canApplyInflatedChip(consumed.second))
        assertNull(lifecycle.consumePending())
    }

    // -------------------------------------------------------------------------
    // Bug 2b: Live Clipboard OTP paste pill while keyboard is open & across focus transitions
    // -------------------------------------------------------------------------

    @Test
    fun `live clipboard OTP copy shows immediately while keyboard is already open even mid-composing`() {
        val state = QuickClipboardState(textTtlMs = 120_000L, sensitiveTtlMs = 60_000L)
        val t0 = 1_000_000L

        // Keyboard is already open; user taps Copy on incoming SMS OTP notification (sensitive clip)
        state.onPrimaryClipChanged(isInputViewShown = true)
        val outcome = state.onTextClipObserved(
            text = "482910",
            clipTimestampMs = t0,
            isSensitive = true,
            alreadyInStore = false,
            showQuickChip = true,
            fromListener = true,
            nowMs = t0 + 50L
        )
        assertTrue(outcome.captured)
        assertFalse("Sensitive OTP must never be persisted to disk history", outcome.shouldPersistToHistory)
        assertTrue("Paste pill must evaluate immediately while keyboard is open", outcome.shouldEvaluateQuickChip)
        assertTrue("Live copy must surface even if previous phone-number digits are in composer", outcome.allowDuringComposing)
        assertTrue("Fresh live copy should clear stale inline autofill chip", outcome.clearStaleInlineAutofill)

        val candidate = state.selectBestTextCandidate(nowMs = t0 + 100L, isPasswordField = false)
        assertTrue(candidate is QuickClipboardState.QuickClipCandidate.SensitiveText)
        assertEquals("482910", (candidate as QuickClipboardState.QuickClipCandidate.SensitiveText).text)
    }

    @Test
    fun `unreadable primaryClip during notification shade focus recovers on retry or focus regain`() {
        val state = QuickClipboardState(textTtlMs = 120_000L, sensitiveTtlMs = 60_000L)
        val t0 = 2_000_000L

        // Verify stepped retry schedule gives notification shade enough time to dismiss
        assertEquals(150L, QuickClipboardState.nextRetryDelayMs(0))
        assertEquals(300L, QuickClipboardState.nextRetryDelayMs(1))
        assertEquals(550L, QuickClipboardState.nextRetryDelayMs(2))
        assertEquals(900L, QuickClipboardState.nextRetryDelayMs(3))
        assertNull(QuickClipboardState.nextRetryDelayMs(4))

        // 1. Copy fires while keyboard is open, but SystemUI holds focus so primaryClip returns null
        state.onPrimaryClipChanged(isInputViewShown = true)
        state.onClipUnreadable()
        assertTrue(state.pendingClipChangeWhileHidden)

        // 2. Window focus returns / retry succeeds 600ms later (fromListener=false, but wasPending=true!)
        val recovered = state.onTextClipObserved(
            text = "739201",
            clipTimestampMs = 0L, // Even without ClipDescription timestamp, wasPending marks it fresh!
            isSensitive = false,
            alreadyInStore = false,
            showQuickChip = true,
            fromListener = false,
            nowMs = t0 + 600L
        )
        assertTrue(recovered.captured)
        assertFalse(state.pendingClipChangeWhileHidden)
        assertTrue(recovered.shouldPersistToHistory)
        assertTrue("Recovered clip must immediately surface quick paste pill", recovered.shouldEvaluateQuickChip)
        assertTrue(recovered.allowDuringComposing)

        val candidate = state.selectBestTextCandidate(nowMs = t0 + 650L, isPasswordField = false)
        assertTrue(candidate is QuickClipboardState.QuickClipCandidate.RegularText)
        assertEquals("739201", (candidate as QuickClipboardState.QuickClipCandidate.RegularText).text)
    }

    @Test
    fun `switching to OTP field re-evaluates unpasted fresh clip and re-copying after dismiss re-surfaces it`() {
        val state = QuickClipboardState(textTtlMs = 120_000L, sensitiveTtlMs = 60_000L)
        val t0 = 3_000_000L

        // Initial capture during onStartInputView(showQuickChip = false)
        val initial = state.onTextClipObserved(
            text = "654321",
            clipTimestampMs = t0,
            isSensitive = false,
            alreadyInStore = false,
            showQuickChip = false,
            fromListener = false,
            nowMs = t0 + 100L
        )
        assertTrue(initial.captured)
        assertFalse(initial.shouldEvaluateQuickChip)

        // Switching focus / restarting=true re-reads same clip with showQuickChip=true -> MUST still evaluate!
        val recheck = state.onTextClipObserved(
            text = "654321",
            clipTimestampMs = t0,
            isSensitive = false,
            alreadyInStore = true,
            showQuickChip = true,
            fromListener = false,
            nowMs = t0 + 500L
        )
        assertTrue("Unpasted fresh clip must still evaluate on field transition", recheck.shouldEvaluateQuickChip)
        assertTrue(
            state.selectBestTextCandidate(nowMs = t0 + 600L, isPasswordField = false)
                is QuickClipboardState.QuickClipCandidate.RegularText
        )

        // Password fields must NOT show regular (non-sensitive) clipboard text
        assertEquals(
            QuickClipboardState.QuickClipCandidate.None,
            state.selectBestTextCandidate(nowMs = t0 + 600L, isPasswordField = true)
        )

        // User pastes the OTP -> consumed & dismissed
        state.markConsumed("654321")
        assertEquals(
            QuickClipboardState.QuickClipCandidate.None,
            state.selectBestTextCandidate(nowMs = t0 + 700L, isPasswordField = false)
        )

        // User explicitly copies the same OTP again (even with clipTimestampMs = 0) -> MUST re-surface!
        val recopied = state.onTextClipObserved(
            text = "654321",
            clipTimestampMs = 0L,
            isSensitive = false,
            alreadyInStore = true,
            showQuickChip = true,
            fromListener = true,
            nowMs = t0 + 2_000L
        )
        assertTrue(recopied.shouldEvaluateQuickChip)
        assertTrue(
            state.selectBestTextCandidate(nowMs = t0 + 2_050L, isPasswordField = false)
                is QuickClipboardState.QuickClipCandidate.RegularText
        )
    }

    // -------------------------------------------------------------------------
    // Issue 1: Automatic SMS/notification OTP detection lifecycle
    // -------------------------------------------------------------------------

    @Test
    fun `detected HSBC SMS OTP surfaces immediately, survives reopen, works on numeric PIN fields, and deduplicates after paste`() {
        val state = QuickClipboardState(
            textTtlMs = 120_000L,
            sensitiveTtlMs = 60_000L,
            otpTtlMs = 300_000L
        )
        val t0 = 4_000_000L

        assertTrue(
            state.onDetectedOtp(
                code = "925041",
                sourceKey = "sms_rx:jm-hsbcin-s:925041:133",
                timestampMs = t0,
                nowMs = t0 + 20L
            )
        )

        // Surfaces immediately on standard fields AND numeric password (PIN/OTP) fields
        val onNormal = state.selectBestTextCandidate(
            nowMs = t0 + 100L,
            isPasswordField = false,
            isTextPasswordField = false
        )
        assertTrue(onNormal is QuickClipboardState.QuickClipCandidate.DetectedOtp)
        assertEquals("925041", (onNormal as QuickClipboardState.QuickClipCandidate.DetectedOtp).code)

        val onNumericOtp = state.selectBestTextCandidate(
            nowMs = t0 + 5_000L,
            isPasswordField = true,
            isTextPasswordField = false
        )
        assertTrue(onNumericOtp is QuickClipboardState.QuickClipCandidate.DetectedOtp)
        assertEquals("925041", (onNumericOtp as QuickClipboardState.QuickClipCandidate.DetectedOtp).code)

        // Skipped on login text-password fields
        assertEquals(
            QuickClipboardState.QuickClipCandidate.None,
            state.selectBestTextCandidate(
                nowMs = t0 + 5_000L,
                isPasswordField = true,
                isTextPasswordField = true
            )
        )

        // Pasting the OTP consumes it; secondary inbox/notification re-scan MUST NOT re-surface it
        state.markConsumed("925041", nowMs = t0 + 6_000L)
        assertEquals(
            QuickClipboardState.QuickClipCandidate.None,
            state.selectBestTextCandidate(nowMs = t0 + 6_100L, isPasswordField = false)
        )
        assertFalse(
            state.onDetectedOtp(
                code = "925041",
                sourceKey = "sms_inbox:99:925041",
                timestampMs = t0,
                nowMs = t0 + 7_000L
            )
        )

        // A brand-new OTP later surfaces cleanly and expires after 5 minutes
        assertTrue(
            state.onDetectedOtp(
                code = "618204",
                sourceKey = "sms_rx:jm-hsbcin-s:618204:134",
                timestampMs = t0 + 20_000L,
                nowMs = t0 + 20_100L
            )
        )
        assertEquals(
            QuickClipboardState.QuickClipCandidate.None,
            state.selectBestTextCandidate(nowMs = t0 + 20_000L + 301_000L, isPasswordField = false)
        )
    }

    // -------------------------------------------------------------------------
    // Issue 2: Bitwarden payment-card inline autofill across unlock & iframe focus
    // -------------------------------------------------------------------------

    @Test
    fun `bitwarden card response arriving while keyboard is hidden survives onStartInput on app resume`() {
        val lifecycle = InlineAutofillLifecycle<String>()
        val t0 = 5_000_000L

        // 1. User tapped "Unlock Bitwarden" on a Chrome card field; keyboard is hidden (!isInputViewShown)
        //    Bitwarden biometric unlock finishes and Android dispatches card datasets before Chrome resumes!
        val genHidden = lifecycle.onResponseReceived(
            response = "CARD-HSBC-4167",
            isEmpty = false,
            barReady = false, // keyboard not yet visible
            packageName = "com.android.chrome",
            nowMs = t0
        )
        assertEquals(-1, genHidden)
        assertNotNull(lifecycle.pendingResponse)

        // 2. Chrome resumes 120ms later and calls onStartInput(restarting=false) -> MUST NOT wipe buffered cards!
        assertFalse(
            lifecycle.onStartInput(
                restarting = false,
                packageName = "com.android.chrome",
                nowMs = t0 + 120L
            )
        )
        val consumed = lifecycle.consumePending()
        assertNotNull("Buffered Bitwarden card response must survive app resume", consumed)
        assertEquals("CARD-HSBC-4167", consumed!!.first)
        assertTrue(lifecycle.markChipRendered(consumed.second))

        // 3. Payment gateway iframe refocuses card field within same app 250ms later -> preserves active chips!
        assertFalse(
            lifecycle.onStartInput(
                restarting = false,
                packageName = "com.android.chrome",
                nowMs = t0 + 370L
            )
        )
        assertTrue(lifecycle.hasRenderedViews)

        // 4. Switching to a completely different app clears old autofill chips cleanly
        assertTrue(
            lifecycle.onStartInput(
                restarting = false,
                packageName = "com.whatsapp",
                nowMs = t0 + 500L
            )
        )
        assertFalse(lifecycle.hasRenderedViews)
    }
}
