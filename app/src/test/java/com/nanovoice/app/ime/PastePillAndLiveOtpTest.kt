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
}
