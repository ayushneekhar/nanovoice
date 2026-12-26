package com.nanovoice.app.ime

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.os.SystemClock
import android.text.Html
import android.text.InputType
import android.util.Size
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import android.widget.inline.InlineContentView
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import com.nanovoice.app.MainActivity
import com.nanovoice.app.NanoVoiceApp
import com.nanovoice.app.R
import com.nanovoice.app.asr.EngineState
import com.nanovoice.app.asr.TranscriptionResult
import com.nanovoice.app.asr.VoiceCommandProcessor
import com.nanovoice.app.asr.VoiceCommandType
import com.nanovoice.app.asr.VoiceCommandUndoSnapshot
import com.nanovoice.app.asr.VoiceTextBuffer
import com.nanovoice.app.audio.AudioRecorder
import com.nanovoice.app.audio.DictationAudioFocusManager
import com.nanovoice.app.audio.StreamingDictationCoordinator
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.data.KeyboardAlignment
import com.nanovoice.app.data.ModelSpec
import com.nanovoice.app.ime.panels.ActivePanel
import com.nanovoice.app.ime.panels.ClipboardPanelView
import com.nanovoice.app.ime.panels.CursorEditPanelView
import com.nanovoice.app.ime.panels.EmojiCatalog
import com.nanovoice.app.ime.panels.EmojiPanelView
import com.nanovoice.app.ime.panels.EmojiSearchBarView
import com.nanovoice.app.ime.panels.InlineResizeBarView
import com.nanovoice.app.ime.panels.PredictionToolbarView
import com.nanovoice.app.ime.panels.VoiceDictationPanelView
import com.nanovoice.app.keyboard.clipboard.ClipboardEntry
import com.nanovoice.app.keyboard.clipboard.ClipboardHistoryStore
import com.nanovoice.app.keyboard.clipboard.DetectedOtpEvent
import com.nanovoice.app.keyboard.clipboard.OtpInboxBus
import com.nanovoice.app.keyboard.clipboard.ScreenshotClipboardObserver
import com.nanovoice.app.keyboard.clipboard.SmsOtpObserver
import com.nanovoice.app.keyboard.dict.DictionaryEngine
import com.nanovoice.app.keyboard.dict.PredictionBarSuggestions
import com.nanovoice.app.keyboard.snippets.ExpandedSnippet
import com.nanovoice.app.keyboard.snippets.SnippetEngine
import com.nanovoice.app.keyboard.snippets.SnippetEntry
import com.nanovoice.app.keyboard.swipe.SwipePoint
import com.nanovoice.app.training.CandidateScoreLog
import com.nanovoice.app.training.LowConfTokenLog
import com.nanovoice.app.training.SensitiveFieldGuard
import com.nanovoice.app.training.SwipePointLog
import com.nanovoice.app.training.TapKeyMetrics
import com.nanovoice.app.training.TypingSessionTracker
import com.nanovoice.app.keyboard.touch.AdaptiveTouchCalibrator
import com.nanovoice.app.training.VoiceLogEvent
import com.nanovoice.app.training.VoiceOutcomeFinalizeReason
import com.nanovoice.app.training.VoiceOutcomeTracker
import com.nanovoice.app.training.WavAudioWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * NanoVoice v2.2 — Daily-driver Microsoft SwiftKey-ergonomic Android keyboard with:
 * - Razor-sharp LRA hardware-primitive haptics (PRIMITIVE_CLICK + USAGE_TOUCH)
 * - Adjustable vertical height (70–120%), horizontal width (75–100%), alignment, and live inline resize bar
 * - Self-improving SQLite unigram + bigram language model with Hinglish protection & QWERTY-proximity autocorrect
 * - Exact SwiftKey zero-delay click-and-drag `.` flick (`! , . ?`), spacebar cursor scrubbing,
 *   and accelerating hold-to-repeat character -> whole-word Backspace
 * - SHARK2 Swipe-to-Type calibrated from exact runtime key centers + silky continuous Bezier ribbon trail
 * - Samsung-style auto-screenshot capture into Clipboard + `InputConnectionCompat.commitContent` image pasting
 * - Native Android 11+ Inline Autofill (Bitwarden, Passkeys, SMS OTPs)
 * - On-the-fly streaming Cohere Transcribe 2 Nano dictation via top-right pinned Mic button
 */
class NanoVoiceImeService : InputMethodService() {

    private data class LastAutocorrect(
        val originalWord: String,
        val correctedWord: String,
        val trailingChar: String,
        val wordStartOffset: Int = -1
    )

    private data class LastSwipe(
        val insertedLength: Int,
        val leadingSpaceAdded: Boolean,
        val candidates: List<String>
    )

    private enum class QuickClipKind {
        NONE,
        IMAGE,
        OTP,
        SENSITIVE_TEXT,
        TEXT
    }

    private sealed class SpecialBarAction {
        data class Snippet(
            val matchedToken: String,
            val primary: ExpandedSnippet,
            val alternatives: List<ExpandedSnippet>
        ) : SpecialBarAction()

        data class Math(
            val evaluation: MathEvaluation
        ) : SpecialBarAction()
    }

    private val app: NanoVoiceApp get() = application as NanoVoiceApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recorder = AudioRecorder()
    private lateinit var audioFocusManager: DictationAudioFocusManager
    private lateinit var haptics: HapticFeedbackHelper
    private lateinit var typingTracker: TypingSessionTracker
    private lateinit var voiceOutcomeTracker: VoiceOutcomeTracker
    private var isSensitiveFieldForTraining = true
    private var typingIdleFlushRunnable: Runnable? = null
    private var voiceIdleFinalizeRunnable: Runnable? = null

    private var settingsJob: Job? = null
    private var dictReadyJob: Job? = null
    private var snippetsJob: Job? = null
    private var voiceObserverJob: Job? = null
    private var otpBusJob: Job? = null
    private var batchTranscribeJob: Job? = null
    private var streamingCoordinator: StreamingDictationCoordinator<TranscriptionResult>? = null
    private var screenshotObserver: ScreenshotClipboardObserver? = null
    private var smsOtpObserver: SmsOtpObserver? = null

    // Root views
    private var rootContainer: ImeRootContainer? = null
    private var overlayView: KeyboardOverlayView? = null
    private var topBar: PredictionToolbarView? = null
    private var resizeBar: InlineResizeBarView? = null
    private var emojiSearchBar: EmojiSearchBarView? = null
    private var panelHost: FrameLayout? = null
    private var keyboardView: SwiftKeyKeyboardView? = null
    private var clipboardPanel: ClipboardPanelView? = null
    private var emojiPanel: EmojiPanelView? = null
    private var cursorPanel: CursorEditPanelView? = null
    private var voicePanel: VoiceDictationPanelView? = null

    // Input & typing state
    private var activePanel = ActivePanel.KEYBOARD
    private var resizeBarVisible = false
    private var emojiSearchActive = false
    private val emojiSearchQuery = StringBuilder()
    private val wordComposer = WordComposer()
    private val autocorrectHistory = AutocorrectHistory()
    private val calibrationTaps by lazy { AdaptiveTouchCalibrator.WordTapBuffer(app.touchCalibrator) }
    private var activeRevertRecord: AutocorrectRecord? = null
    private var activeSpecialBarAction: SpecialBarAction? = null
    private var currentSuggestions = PredictionBarSuggestions()
    private var lastAutocorrect: LastAutocorrect? = null
    private var lastSwipe: LastSwipe? = null
    private val punctuationAutoSpacer = PunctuationAutoSpacer()
    private var lastSpaceTapMs = 0L
    private var lastKnownSelStart = -1
    private var lastKnownSelEnd = -1
    // Prevents async Compose/WebView onUpdateSelection callbacks from wiping active composing mid-word!
    private var ignoreSelectionUpdatesUntilMs = 0L

    // Granular field input policy (password/incognito exclusion, email & phone learning/predictions)
    private var fieldPolicy = FieldInputPolicy.DEFAULT
    private var hasTypedInCurrentField = false

    // Voice dictation state
    private var isVoiceRecording = false
    private var isVoiceFinalizing = false
    private var voicePreview: String? = null
    private val hasVoiceComposing get() = voicePreview != null
    private var toolbarPreviewOnly = false
    private var voiceFeedback: String? = null
    private var voiceHadResult = false
    private var voiceSegmentNeedsLeadingSpace = false
    private val voiceTurnCommittedText = StringBuilder()
    private val dictatedUtteranceHistory = ArrayDeque<String>()
    private var activeVoiceCommandUndo: VoiceCommandUndoSnapshot? = null

    // Android Inline Autofill state
    private val inlineAutofill = InlineAutofillLifecycle<InlineSuggestionsResponse>()

    // System clipboard & screenshot quick-chip state
    private var clipboardManager: ClipboardManager? = null
    private val quickClipboardState = QuickClipboardState(
        textTtlMs = QUICK_TEXT_CLIP_TTL_MS,
        sensitiveTtlMs = SENSITIVE_CLIP_TTL_MS
    )
    private var lastCapturedImageEntry: ClipboardEntry? = null
    private var lastCapturedImageTimeMs = 0L
    private var dismissedQuickImageId: String? = null
    private var activeQuickClipKind = QuickClipKind.NONE
    private var pendingClipRetryRunnable: Runnable? = null
    private var clearSensitiveClipRunnable: Runnable? = null
    private var clearDetectedOtpRunnable: Runnable? = null

    private val primaryClipListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            handlePrimaryClipChanged()
        } else {
            mainHandler.post { handlePrimaryClipChanged() }
        }
    }

    private fun handlePrimaryClipChanged() {
        quickClipboardState.onPrimaryClipChanged(isInputViewShown)
        val showQuick = activePanel == ActivePanel.KEYBOARD
        val captured = captureCurrentPrimaryClip(showQuickChip = showQuick, fromListener = true)
        if (!captured) {
            quickClipboardState.onClipUnreadable()
            if (isInputViewShown) {
                scheduleClipboardCaptureRetry(showQuickChip = showQuick)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        haptics = HapticFeedbackHelper(this)
        audioFocusManager = DictationAudioFocusManager(this)
        typingTracker = TypingSessionTracker(
            scheduleIdleFlush = { delayMs, token ->
                typingIdleFlushRunnable?.let { mainHandler.removeCallbacks(it) }
                val r = Runnable {
                    typingIdleFlushRunnable = null
                    typingTracker.onIdleFlushTimerFired(token)
                }
                typingIdleFlushRunnable = r
                mainHandler.postDelayed(r, delayMs)
            },
            cancelIdleFlush = {
                typingIdleFlushRunnable?.let { mainHandler.removeCallbacks(it) }
                typingIdleFlushRunnable = null
            },
            onEmit = { event ->
                app.trainingLogRepository.logTypingEvent(event)
            }
        )
        voiceOutcomeTracker = VoiceOutcomeTracker(
            scheduleIdleFinalize = { delayMs, token ->
                voiceIdleFinalizeRunnable?.let { mainHandler.removeCallbacks(it) }
                val r = Runnable {
                    voiceIdleFinalizeRunnable = null
                    val (before, after) = readEditorContextForVoiceOutcome()
                    voiceOutcomeTracker.onIdleTimerFired(token, before, after)
                }
                voiceIdleFinalizeRunnable = r
                mainHandler.postDelayed(r, delayMs)
            },
            cancelIdleFinalize = {
                voiceIdleFinalizeRunnable?.let { mainHandler.removeCallbacks(it) }
                voiceIdleFinalizeRunnable = null
            },
            onEmitOutcome = { outcome ->
                app.trainingLogRepository.logVoiceOutcome(outcome)
            }
        )
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        try {
            clipboardManager?.addPrimaryClipChangedListener(primaryClipListener)
        } catch (_: Exception) {
        }

        screenshotObserver = ScreenshotClipboardObserver(
            context = this,
            store = app.clipboardHistoryStore,
            imagesDir = app.clipboardImagesDir,
            scope = scope,
            onNewImageCaptured = { entry, showQuickChip ->
                onNewImageClipAvailable(entry, showQuickChip = showQuickChip)
            }
        )
        if (app.settingsRepository.settings.value.screenshotToClipboard) {
            screenshotObserver?.startObserving()
        }
        smsOtpObserver = SmsOtpObserver(
            context = this,
            scope = scope,
            onOtpDetected = { event ->
                onLiveOtpDetected(event, fromLiveArrival = true)
            }
        )
        if (app.settingsRepository.settings.value.smsOtpAutoDetect) {
            smsOtpObserver?.startObserving()
        }
        captureCurrentPrimaryClip(showQuickChip = false)
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onCreateInputView(): View {
        val mainColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(KeyboardTheme.BG)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val top = PredictionToolbarView(this).apply {
            listener = object : PredictionToolbarView.Listener {
                override fun onToggleToolbarExpanded(expanded: Boolean) {
                    haptics.tap(this@apply)
                    app.settingsRepository.setToolbarExpanded(expanded)
                }

                override fun onSelectPanel(panel: ActivePanel) {
                    haptics.tap(this@apply)
                    switchPanel(panel)
                }

                override fun onToggleResizeBar() {
                    haptics.tap(this@apply)
                    toggleInlineResizeBar()
                }

                override fun onOpenSettings() {
                    haptics.tap(this@apply)
                    openMainApp()
                }

                override fun onMicTap() {
                    haptics.tap(this@apply)
                    handleMicButtonTap()
                }

                override fun onVoiceCancel() {
                    haptics.tap(this@apply)
                    cancelVoiceDictation(returnToKeyboard = true)
                }

                override fun onVoiceDone() {
                    haptics.tap(this@apply)
                    if (isVoiceRecording && !isVoiceFinalizing) {
                        stopVoiceDictation()
                    }
                }

                override fun onSuggestionTap(slotIndex: Int, word: String) {
                    haptics.tap(this@apply)
                    handleSuggestionTap(slotIndex, word)
                }

                override fun onSuggestionLongPress(word: String) {
                    haptics.longPress(this@apply)
                    handleSuggestionForget(word)
                }

                override fun onEmojiSuggestionTap(emoji: String) {
                    haptics.tap(this@apply)
                    handleEmojiSuggestionTap(emoji)
                }

                override fun onQuickClipboardPasteText(text: String) {
                    haptics.tap(this@apply)
                    if (pasteText(text)) markQuickTextClipConsumed(text)
                }

                override fun onQuickClipboardPasteImage(entry: ClipboardEntry) {
                    haptics.tap(this@apply)
                    if (commitImageClip(entry)) {
                        dismissedQuickImageId = entry.id
                        topBar?.clearQuickClipboard()
                        activeQuickClipKind = QuickClipKind.NONE
                    }
                }

                override fun onDismissQuickClipboard() {
                    dismissCurrentQuickClipboard()
                }

                override fun onDismissInlineAutofill() {
                    haptics.tap(this@apply)
                    inlineAutofill.onClearedByUserTyping()
                    maybeShowQuickClipboardChip()
                    refreshSuggestions()
                }

                override fun onUndoVoiceCommand() {
                    haptics.tap(this@apply)
                    handleUndoVoiceCommand()
                }

                override fun onDismissVoiceCommandUndo() {
                    activeVoiceCommandUndo = null
                }
            }
        }
        topBar = top
        mainColumn.addView(top)

        // Compact live inline Resize Bar (hidden until user taps Resize in toolbar)
        val resBar = InlineResizeBarView(this).apply {
            visibility = View.GONE
            listener = object : InlineResizeBarView.Listener {
                override fun onAdjustHeight(newPercent: Int) {
                    haptics.tick(this@apply)
                    app.settingsRepository.setKeyboardHeightPercent(newPercent)
                }

                override fun onAdjustWidth(newPercent: Int) {
                    haptics.tick(this@apply)
                    app.settingsRepository.setKeyboardWidthPercent(newPercent)
                }

                override fun onSelectAlignment(alignment: KeyboardAlignment) {
                    haptics.tap(this@apply)
                    app.settingsRepository.setKeyboardAlignment(alignment)
                }

                override fun onResetSize() {
                    haptics.tap(this@apply)
                    app.settingsRepository.resetKeyboardSize()
                }

                override fun onDone() {
                    haptics.tap(this@apply)
                    setInlineResizeVisible(false)
                }
            }
        }
        resizeBar = resBar
        mainColumn.addView(resBar)

        // Compact Emoji Search bar (hidden until user taps "Search emojis" in the Emoji panel)
        val eSearchBar = EmojiSearchBarView(this).apply {
            visibility = View.GONE
            listener = object : EmojiSearchBarView.Listener {
                override fun onEmojiPicked(emoji: String) {
                    haptics.tap(this@apply)
                    insertEmojiFromSearch(emoji)
                }

                override fun onClearQuery() {
                    haptics.tap(this@apply)
                    if (emojiSearchQuery.isNotEmpty()) {
                        emojiSearchQuery.setLength(0)
                        refreshEmojiSearchResults()
                    } else {
                        closeEmojiSearch(returnToEmojiGrid = true)
                    }
                }

                override fun onBackToEmojiGrid() {
                    haptics.tap(this@apply)
                    closeEmojiSearch(returnToEmojiGrid = true)
                }

                override fun onCloseSearch() {
                    haptics.tap(this@apply)
                    closeEmojiSearch(returnToEmojiGrid = false)
                }
            }
        }
        emojiSearchBar = eSearchBar
        mainColumn.addView(eSearchBar)

        val host = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        panelHost = host

        val overlay = KeyboardOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        overlayView = overlay

        // 1. SwiftKey QWERTY / Symbols Keyboard View
        val kb = SwiftKeyKeyboardView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            this.overlayView = overlay
            this.haptics = this@NanoVoiceImeService.haptics
            this.touchCalibrator = app.touchCalibrator
            listener = object : SwiftKeyKeyboardView.Listener {
                override fun onTextKey(text: String, tapMetrics: TapKeyMetrics?) = handleTextKey(text, tapMetrics)
                override fun onBackspaceTap() = handleBackspaceTap()
                override fun onBackspaceWordDelete() = handleBackspaceWordDelete()
                override fun onSpaceTap() = handleSpaceTap()
                override fun onEnterTap() = handleEnterTap()
                override fun onShiftTap() = handleShiftTap()
                override fun onShiftDoubleTap() = handleShiftDoubleTap()
                override fun onEmojiToggle() {
                    switchPanel(if (activePanel == ActivePanel.EMOJI) ActivePanel.KEYBOARD else ActivePanel.EMOJI)
                }
                override fun onCursorStep(delta: Int) = handleCursorStep(delta)
                override fun onCursorVerticalStep(delta: Int) = handleCursorVerticalStep(delta)
                override fun onSwipeCompleted(normalizedPath: List<SwipePoint>, timedPath: List<SwipePointLog>) =
                    handleSwipeCompleted(normalizedPath, timedPath, appendTrailingSpace = false)
                override fun onSwipeWordBoundary(normalizedPath: List<SwipePoint>, timedPath: List<SwipePointLog>) =
                    handleSwipeCompleted(normalizedPath, timedPath, appendTrailingSpace = true)
            }
        }
        keyboardView = kb
        host.addView(kb)

        // 2. Unified Text + Image Clipboard History Panel
        val clipPanel = ClipboardPanelView(this).apply {
            visibility = View.GONE
            listener = object : ClipboardPanelView.Listener {
                override fun onPasteTextClip(text: String) {
                    haptics.tap(this@apply)
                    if (pasteText(text)) switchPanel(ActivePanel.KEYBOARD)
                }

                override fun onPasteImageClip(entry: ClipboardEntry) {
                    haptics.tap(this@apply)
                    if (commitImageClip(entry)) {
                        dismissedQuickImageId = entry.id
                        switchPanel(ActivePanel.KEYBOARD)
                    }
                }

                override fun onTogglePin(id: String) {
                    haptics.tap(this@apply)
                    app.clipboardHistoryStore.togglePin(id)
                    renderClipboardPanel()
                }

                override fun onDeleteClip(id: String) {
                    haptics.tap(this@apply)
                    app.clipboardHistoryStore.delete(id)
                    renderClipboardPanel()
                }

                override fun onClearUnpinned() {
                    haptics.longPress(this@apply)
                    app.clipboardHistoryStore.clearUnpinned()
                    renderClipboardPanel()
                }

                override fun onPasteSnippet(entry: SnippetEntry) {
                    haptics.tap(this@apply)
                    val expanded = SnippetEngine.expandTemplate(entry.expansion)
                    val ic = currentInputConnection
                    val prevWords = if (ic != null && isTrainingLoggingActive()) {
                        val (p1, p2) = extractPreviousTokensBeforeCurrent(ic, skipChars = 0)
                        buildPrevWordsList(p1, p2)
                    } else {
                        emptyList()
                    }
                    if (!pasteText(expanded)) return
                    if (isTrainingLoggingActive()) {
                        refreshTypingKeyboardMetrics()
                        typingTracker.onSnippetExpanded(entry.trigger, expanded, prevWords)
                    }
                    switchPanel(ActivePanel.KEYBOARD)
                }

                override fun onOpenSnippetsManager() {
                    haptics.tap(this@apply)
                    openMainApp(openSheet = MainActivity.SHEET_SNIPPETS)
                }

                override fun onBackToKeyboard() {
                    haptics.tap(this@apply)
                    switchPanel(ActivePanel.KEYBOARD)
                }
            }
        }
        clipboardPanel = clipPanel
        host.addView(clipPanel)

        // 3. Emoji Picker Panel
        val emoPanel = EmojiPanelView(this).apply {
            visibility = View.GONE
            listener = object : EmojiPanelView.Listener {
                override fun onEmojiSelected(emoji: String) {
                    haptics.tap(this@apply)
                    commitComposingBeforeNonWord()
                    markImeEdit()
                    currentInputConnection?.commitText(emoji, 1)
                    punctuationAutoSpacer.reset()
                    clearTransientUndoState()
                }

                override fun onBackspaceTap() {
                    haptics.tap(this@apply)
                    handleBackspaceTap()
                }

                override fun onBackToKeyboard() {
                    haptics.tap(this@apply)
                    switchPanel(ActivePanel.KEYBOARD)
                }

                override fun onOpenSearch() {
                    haptics.tap(this@apply)
                    openEmojiSearch()
                }
            }
        }
        emojiPanel = emoPanel
        host.addView(emoPanel)

        // 4. Cursor / Text Edit Panel
        val curPanel = CursorEditPanelView(this).apply {
            visibility = View.GONE
            listener = object : CursorEditPanelView.Listener {
                override fun onArrowKey(keyCode: Int, shiftHeld: Boolean) {
                    haptics.tick(this@apply)
                    commitComposingBeforeNonWord()
                    sendNavKeyEvent(keyCode, shiftHeld)
                }

                override fun onSelectAll() {
                    haptics.tap(this@apply)
                    commitComposingBeforeNonWord()
                    currentInputConnection?.performContextMenuAction(android.R.id.selectAll)
                }

                override fun onCopy() {
                    haptics.tap(this@apply)
                    if (currentInputConnection?.performContextMenuAction(android.R.id.copy) != true) {
                        topBar?.showTransientFeedback("Could not copy here")
                    } else {
                        topBar?.showTransientFeedback("Copied")
                    }
                }

                override fun onCut() {
                    haptics.tap(this@apply)
                    if (currentInputConnection?.performContextMenuAction(android.R.id.cut) != true) {
                        topBar?.showTransientFeedback("Could not cut here")
                    } else {
                        topBar?.showTransientFeedback("Cut")
                    }
                }

                override fun onPaste() {
                    haptics.tap(this@apply)
                    commitComposingBeforeNonWord()
                    if (currentInputConnection?.performContextMenuAction(android.R.id.paste) != true) {
                        topBar?.showTransientFeedback("Could not paste here")
                    }
                }

                override fun onBackspaceTap() {
                    haptics.tap(this@apply)
                    handleBackspaceTap()
                }

                override fun onBackToKeyboard() {
                    haptics.tap(this@apply)
                    switchPanel(ActivePanel.KEYBOARD)
                }
            }
        }
        cursorPanel = curPanel
        host.addView(curPanel)

        // 5. Compact Inline NanoVoice Live Dictation Panel
        val vPanel = VoiceDictationPanelView(this).apply {
            visibility = View.GONE
            listener = object : VoiceDictationPanelView.Listener {
                override fun onToggleTranscriptMode() {
                    haptics.tap(this@apply)
                    app.settingsRepository.toggleTranscriptMode()
                }

                override fun onToggleLiveStreaming() {
                    haptics.tap(this@apply)
                    val nowLive = app.settingsRepository.toggleLiveStreamingDictation()
                    topBar?.showTransientFeedback(if (nowLive) "Live on-the-fly ON" else "Transcribe on Stop")
                }

                override fun onOpenSettings() {
                    haptics.tap(this@apply)
                    openMainApp()
                }

                override fun onStopOrStartMic() {
                    haptics.tap(this@apply)
                    handleMicButtonTap()
                }

                override fun onCancelDictation() {
                    haptics.longPress(this@apply)
                    cancelVoiceDictation(returnToKeyboard = true)
                }

                override fun onBackToQwerty() {
                    haptics.tap(this@apply)
                    if (isVoiceRecording) {
                        stopVoiceDictation()
                    } else {
                        cancelVoiceDictation(returnToKeyboard = true)
                    }
                }

                override fun onBackspaceTap() {
                    haptics.tap(this@apply)
                    handleBackspaceTap()
                }

                override fun onEnterTap() {
                    haptics.tap(this@apply)
                    handleEnterTap()
                }
            }
        }
        voicePanel = vPanel
        host.addView(vPanel)

        mainColumn.addView(host)

        val rootFrame = ImeRootContainer(this, mainColumn, overlay) {
            onImeWindowFocusGained()
        }.apply {
            setBackgroundColor(KeyboardTheme.BG)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        rootContainer = rootFrame

        applySettings(app.settingsRepository.settings.value)
        bindObservers()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isInputViewShown) {
            consumePendingInlineSuggestionsResponse()
        }
        return rootFrame
    }

    /**
     * Compact root container that:
     * - Strictly wraps contentChild height (never expands IME window to fullscreen)
     * - Supports dynamic horizontal width scaling (75–100%) and Left / Center / Right alignment
     * - Positions overlayChild identically on top of contentChild so floating key previews &
     *   SwiftKey 4-key popups stay pixel-aligned at every width & height setting
     */
    private class ImeRootContainer(
        context: Context,
        private val contentChild: View,
        private val overlayChild: View,
        private val onWindowFocusGained: () -> Unit
    ) : FrameLayout(context) {
        var widthPercent: Int = AppSettings.DEFAULT_KEYBOARD_WIDTH_PERCENT
            set(value) {
                val clamped = value.coerceIn(
                    AppSettings.MIN_KEYBOARD_WIDTH_PERCENT,
                    AppSettings.MAX_KEYBOARD_WIDTH_PERCENT
                )
                if (field != clamped) {
                    field = clamped
                    requestLayout()
                }
            }
        var alignment: KeyboardAlignment = KeyboardAlignment.CENTER
            set(value) {
                if (field != value) {
                    field = value
                    requestLayout()
                }
            }

        init {
            addView(contentChild)
            addView(overlayChild)
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (hasWindowFocus) {
                onWindowFocusGained()
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val fullW = MeasureSpec.getSize(widthMeasureSpec)
            val targetW = if (fullW > 0) {
                ((fullW * widthPercent) / 100f).toInt().coerceAtLeast(1)
            } else {
                fullW
            }
            val childWSpec = MeasureSpec.makeMeasureSpec(targetW, MeasureSpec.EXACTLY)
            contentChild.measure(childWSpec, heightMeasureSpec)
            val measuredW = contentChild.measuredWidth
            val measuredH = contentChild.measuredHeight
            overlayChild.measure(
                MeasureSpec.makeMeasureSpec(measuredW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(measuredH, MeasureSpec.EXACTLY)
            )
            setMeasuredDimension(fullW, measuredH)
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            val fullW = right - left
            val cw = contentChild.measuredWidth
            val ch = contentChild.measuredHeight
            val offsetX = when (alignment) {
                KeyboardAlignment.LEFT -> 0
                KeyboardAlignment.CENTER -> ((fullW - cw) / 2).coerceAtLeast(0)
                KeyboardAlignment.RIGHT -> (fullW - cw).coerceAtLeast(0)
            }
            contentChild.layout(offsetX, 0, offsetX + cw, ch)
            overlayChild.layout(offsetX, 0, offsetX + cw, ch)
        }
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        // A replacement editor must never receive a previous field's asynchronous result.
        if (!restarting) abandonVoiceTurn()
        val clearedInline = inlineAutofill.onStartInput(
            restarting = restarting,
            packageName = attribute?.packageName,
            nowMs = SystemClock.uptimeMillis()
        )
        if (clearedInline) {
            topBar?.clearInlineAutofillViews()
        }
        if (!restarting) {
            finalizeActiveVoiceOutcome(VoiceOutcomeFinalizeReason.FIELD_CHANGE)
            typingTracker.flushPending()
            learnActiveTokenOnFieldEnd()
            autocorrectHistory.clear()
            dictatedUtteranceHistory.clear()
            lastKnownSelStart = -1
            lastKnownSelEnd = -1
            hasTypedInCurrentField = false
        }
        resetComposingAndUndoState()
        updateFieldFlags(attribute)
        typingTracker.startSession(
            appPkg = attribute?.packageName.orEmpty(),
            orientation = currentOrientationLabel(),
            kbW = keyboardView?.width ?: 0,
            kbH = keyboardView?.height ?: 0,
            loggingAllowed = isTrainingLoggingActive(),
            generateNewSessionId = !restarting
        )
        keyboardView?.enterAction = EnterAction.fromEditorInfo(attribute)
        if (isInputViewShown) {
            keyboardView?.setPageForEditorInfo(attribute, preserveManualOverride = restarting)
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        @Suppress("DEPRECATION")
        window?.window?.navigationBarColor = KeyboardTheme.BG
        app.ensureDictionariesLoaded()
        updateFieldFlags(info)
        val settings = app.settingsRepository.settings.value
        applySettings(settings)
        keyboardView?.enterAction = EnterAction.fromEditorInfo(info)
        keyboardView?.setPageForEditorInfo(info, preserveManualOverride = restarting)
        setInlineResizeVisible(false)
        closeEmojiSearch(returnToEmojiGrid = false)
        switchPanel(ActivePanel.KEYBOARD)

        val clipCaptured = captureCurrentPrimaryClip(showQuickChip = false)
        if (!clipCaptured) {
            scheduleClipboardCaptureRetry(showQuickChip = activePanel == ActivePanel.KEYBOARD)
        }
        if (settings.screenshotToClipboard) {
            screenshotObserver?.startObserving()
            screenshotObserver?.scanRecentScreenshotsAsync(maxAgeMs = 120_000L)
        }
        if (settings.smsOtpAutoDetect) {
            smsOtpObserver?.startObserving()
            OtpInboxBus.latestOtp.value?.let { pendingOtp ->
                onLiveOtpDetected(pendingOtp, fromLiveArrival = false)
            }
            smsOtpObserver?.scanRecentSmsOtpAsync()
        }

        if (info != null && info.initialSelStart >= 0 && info.initialSelEnd >= 0) {
            lastKnownSelStart = info.initialSelStart
            lastKnownSelEnd = info.initialSelEnd
        }
        val ic = currentInputConnection
        if (ic != null &&
            wordComposer.isEmpty &&
            info != null &&
            info.initialSelStart >= 0 &&
            info.initialSelStart == info.initialSelEnd
        ) {
            tryAttachWordAtCursor(ic, cursorPos = info.initialSelStart)
        }

        maybeShowQuickClipboardChip()
        updateAutoCapitalization()
        refreshSuggestions()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            consumePendingInlineSuggestionsResponse()
            topBar?.refreshInlineAutofillClipping()
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        recoverLiveClipboard()
        if (app.settingsRepository.settings.value.smsOtpAutoDetect) {
            smsOtpObserver?.startObserving()
            OtpInboxBus.latestOtp.value?.let { pendingOtp ->
                onLiveOtpDetected(pendingOtp, fromLiveArrival = false)
            }
            smsOtpObserver?.scanRecentSmsOtpAsync()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            consumePendingInlineSuggestionsResponse()
            topBar?.refreshInlineAutofillClipping()
        }
    }

    private fun onImeWindowFocusGained() {
        if (!isInputViewShown) return
        if (quickClipboardState.pendingClipChangeWhileHidden || pendingClipRetryRunnable != null) {
            recoverLiveClipboard()
        } else {
            val showQuick = activePanel == ActivePanel.KEYBOARD
            captureCurrentPrimaryClip(showQuickChip = showQuick)
        }
    }

    private fun recoverLiveClipboard() {
        cancelClipboardCaptureRetry()
        val showQuick = activePanel == ActivePanel.KEYBOARD
        val captured = captureCurrentPrimaryClip(showQuickChip = showQuick)
        if (!captured) {
            scheduleClipboardCaptureRetry(showQuickChip = showQuick)
        } else {
            maybeShowQuickClipboardChip()
        }
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        cancelClipboardCaptureRetry()
        abandonVoiceTurn()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (newSelStart >= 0 && newSelEnd >= 0) {
            lastKnownSelStart = newSelStart
            lastKnownSelEnd = newSelEnd
        }
        observeEditorForVoiceOutcome(newSelStart, newSelEnd)
        if (quickClipboardState.pendingClipChangeWhileHidden && isInputViewShown) {
            val showQuick = activePanel == ActivePanel.KEYBOARD
            if (!captureCurrentPrimaryClip(showQuickChip = showQuick)) {
                scheduleClipboardCaptureRetry(showQuickChip = showQuick)
            }
        }
        if (isVoiceRecording || isVoiceFinalizing) return

        // Ignore async selection echoes triggered by our own keystrokes/commits (fixes Compose OutlinedTextField!)
        if (SystemClock.uptimeMillis() < ignoreSelectionUpdatesUntilMs) {
            return
        }

        val ic = currentInputConnection
        // Active range selection -> finish composing and reset transient undo
        if (newSelStart != newSelEnd) {
            if (wordComposer.isNotEmpty) {
                if (wordComposer.attachedToIc) {
                    markImeEdit()
                    ic?.finishComposingText()
                }
                wordComposer.clear()
            }
            activeRevertRecord = null
            punctuationAutoSpacer.reset()
            clearTransientUndoState()
            updateAutoCapitalization()
            refreshSuggestions()
            return
        }

        // Cursor moved within the already-active composing span -> keep composing & update offset
        if (wordComposer.isNotEmpty &&
            wordComposer.attachedToIc &&
            candidatesStart >= 0 &&
            candidatesEnd >= candidatesStart &&
            newSelStart in candidatesStart..candidatesEnd &&
            (candidatesEnd - candidatesStart) == wordComposer.length
        ) {
            val newOffsetInWord = newSelStart - candidatesStart
            wordComposer.updateCursorOffsetInCurrentWord(newOffsetInWord, candidatesStart)
            if (oldSelStart != newSelStart) {
                punctuationAutoSpacer.reset()
                clearTransientUndoState()
                refreshSuggestions()
            }
            return
        }

        val cursorMoved = oldSelStart != newSelStart || oldSelEnd != newSelEnd
        val composingDropped = wordComposer.isNotEmpty && (
            (candidatesStart >= 0 && candidatesEnd >= candidatesStart &&
                newSelStart !in candidatesStart..candidatesEnd) ||
                (candidatesStart == -1 && candidatesEnd == -1 && absDelta(newSelStart, oldSelStart) > 1)
            )

        if (composingDropped || cursorMoved) {
            if (wordComposer.isNotEmpty) {
                if (wordComposer.attachedToIc) {
                    markImeEdit()
                    ic?.finishComposingText()
                }
                wordComposer.clear()
            }
            activeRevertRecord = null
            punctuationAutoSpacer.reset()
            clearTransientUndoState()

            // Context-aware word re-composing: re-attach existing word at cursor & populate predictions
            if (ic != null && activePanel == ActivePanel.KEYBOARD && !emojiSearchActive) {
                tryAttachWordAtCursor(ic, cursorPos = newSelStart)
            }
            updateAutoCapitalization()
            refreshSuggestions()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        cancelClipboardCaptureRetry()
        keyboardView?.cancelActiveGestures()
        overlayView?.clearAll()
        if (finishingInput) {
            finalizeActiveVoiceOutcome(VoiceOutcomeFinalizeReason.FIELD_CHANGE)
            typingTracker.flushPending()
            learnActiveTokenOnFieldEnd()
        }
        finishTouchCalibrationForField()
        if (inlineAutofill.onFinishInputView(finishingInput)) {
            topBar?.clearInlineAutofillViews()
        }
        abandonVoiceTurn()
        if (finishingInput) {
            autocorrectHistory.clear()
            dictatedUtteranceHistory.clear()
            lastKnownSelStart = -1
            lastKnownSelEnd = -1
            hasTypedInCurrentField = false
        }
        closeEmojiSearch(returnToEmojiGrid = false)
        resetComposingAndUndoState()
    }

    override fun onFinishInput() {
        abandonVoiceTurn()
        super.onFinishInput()
        finalizeActiveVoiceOutcome(VoiceOutcomeFinalizeReason.FIELD_CHANGE)
        typingTracker.flushPending()
        learnActiveTokenOnFieldEnd()
        finishTouchCalibrationForField()
        clearInlineAutofillState()
        autocorrectHistory.clear()
        dictatedUtteranceHistory.clear()
        lastKnownSelStart = -1
        lastKnownSelEnd = -1
        hasTypedInCurrentField = false
        closeEmojiSearch(returnToEmojiGrid = false)
        resetComposingAndUndoState()
    }

    override fun onDestroy() {
        cancelClipboardCaptureRetry()
        typingIdleFlushRunnable?.let { mainHandler.removeCallbacks(it) }
        typingIdleFlushRunnable = null
        voiceIdleFinalizeRunnable?.let { mainHandler.removeCallbacks(it) }
        voiceIdleFinalizeRunnable = null
        if (::typingTracker.isInitialized) {
            typingTracker.flushPending()
        }
        if (::voiceOutcomeTracker.isInitialized) {
            voiceOutcomeTracker.discardActive()
        }
        clearTransientSensitiveClip(clearBar = false)
        clearDetectedOtpRunnable?.let { mainHandler.removeCallbacks(it) }
        clearDetectedOtpRunnable = null
        try {
            clipboardManager?.removePrimaryClipChangedListener(primaryClipListener)
        } catch (_: Exception) {
        }
        screenshotObserver?.stopObserving()
        smsOtpObserver?.stopObserving()
        abandonVoiceTurn()
        if (::audioFocusManager.isInitialized) {
            audioFocusManager.release()
        }
        settingsJob?.cancel()
        dictReadyJob?.cancel()
        snippetsJob?.cancel()
        voiceObserverJob?.cancel()
        otpBusJob?.cancel()
        batchTranscribeJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    // -------------------------------------------------------------------------
    // Native Android 11+ Inline Autofill (Bitwarden / Passkeys / SMS OTPs)
    // -------------------------------------------------------------------------

    private fun clearInlineAutofillState() {
        inlineAutofill.clear()
        topBar?.clearInlineAutofillViews()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    @SuppressLint("RestrictedApi")
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest {
        val styleBuilder = UiVersions.newStylesBuilder()
        val style = InlineSuggestionUi.newStyleBuilder()
            .setSingleIconChipStyle(
                ViewStyle.Builder()
                    .setBackground(Icon.createWithResource(this, R.drawable.bg_inline_autofill_chip))
                    .setPadding(dp(8), dp(2), dp(8), dp(2))
                    .build()
            )
            .setChipStyle(
                ViewStyle.Builder()
                    .setBackground(Icon.createWithResource(this, R.drawable.bg_inline_autofill_chip))
                    .setPadding(dp(10), dp(3), dp(10), dp(3))
                    .build()
            )
            .setStartIconStyle(
                ImageViewStyle.Builder()
                    .setLayoutMargin(0, 0, dp(6), 0)
                    .build()
            )
            .setTitleStyle(
                TextViewStyle.Builder()
                    .setTextColor(KeyboardTheme.TEXT_PRIMARY)
                    .setTextSize(13.5f)
                    .build()
            )
            .setSubtitleStyle(
                TextViewStyle.Builder()
                    .setTextColor(KeyboardTheme.TEXT_SECONDARY)
                    .setTextSize(11.5f)
                    .build()
            )
            .setEndIconStyle(
                ImageViewStyle.Builder()
                    .setLayoutMargin(dp(6), 0, 0, 0)
                    .build()
            )
            .build()
        styleBuilder.addStyle(style)
        val stylesBundle = styleBuilder.build()

        val maxChipWidth = (resources.displayMetrics.widthPixels * 0.85f).toInt()
            .coerceIn(dp(200), dp(360))
        val minSize = Size(dp(36), dp(28))
        val maxSize = Size(maxChipWidth, dp(42))

        // Provide generous specs so providers like Bitwarden (multiple payment cards + pinned vault
        // action) and GMS can style every suggestion chip without hitting spec-count caps.
        val specs = List(INLINE_SPEC_COUNT) {
            InlinePresentationSpec.Builder(minSize, maxSize)
                .setStyle(stylesBundle)
                .build()
        }

        val requestBuilder = InlineSuggestionsRequest.Builder(specs)
            .setMaxSuggestionCount(InlineSuggestionsRequest.SUGGESTION_COUNT_UNLIMITED)
            .setSupportedLocales(LocaleList.getDefault())
            .setExtras(uiExtras)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val tooltipSpec = InlinePresentationSpec.Builder(
                Size(dp(36), dp(28)),
                Size(maxChipWidth, dp(64))
            ).setStyle(stylesBundle).build()
            requestBuilder.setInlineTooltipPresentationSpec(tooltipSpec)
        }
        return requestBuilder.build()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        val bar = topBar
        val isEmpty = response.inlineSuggestions.isEmpty()
        val barReady = bar != null && isInputViewShown
        val gen = inlineAutofill.onResponseReceived(
            response = response,
            isEmpty = isEmpty,
            barReady = barReady,
            packageName = currentInputEditorInfo?.packageName,
            nowMs = SystemClock.uptimeMillis()
        )
        if (bar == null || gen < 0) {
            return true
        }
        renderInlineSuggestionsResponse(bar, response, gen)
        return true
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun consumePendingInlineSuggestionsResponse() {
        val bar = topBar ?: return
        if (!isInputViewShown) return
        val (pending, gen) = inlineAutofill.consumePending() ?: return
        renderInlineSuggestionsResponse(bar, pending, gen)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun renderInlineSuggestionsResponse(
        bar: PredictionToolbarView,
        response: InlineSuggestionsResponse,
        gen: Int
    ) {
        bar.clearInlineAutofillViews()

        val rawSuggestions = response.inlineSuggestions
        if (rawSuggestions.isEmpty()) {
            maybeShowQuickClipboardChip()
            refreshSuggestions()
            return
        }

        // Order unpinned data chips (e.g. Bitwarden payment cards / logins) ahead of pinned action chips
        val suggestions = rawSuggestions.sortedBy { if (it.info.isPinned) 1 else 0 }
        val wrapSize = Size(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val inflatedByIndex = arrayOfNulls<InlineContentView>(suggestions.size)

        fun applyInflatedView(index: Int, contentView: InlineContentView) {
            if (!inlineAutofill.canApplyInflatedChip(gen) || topBar !== bar) {
                return
            }
            inflatedByIndex[index] = contentView
            var insertPos = 0
            for (i in 0 until index) {
                if (inflatedByIndex[i] != null) insertPos++
            }
            inlineAutofill.markChipRendered(gen)
            bar.addInlineAutofillView(contentView, insertPos)
        }

        fun inflateWithFallback(index: Int, suggestion: InlineSuggestion) {
            val fallbackSize = runCatching { suggestion.info.inlinePresentationSpec.maxSize }
                .getOrNull()
                ?: Size(dp(240), dp(40))
            val inflateFallback = {
                try {
                    suggestion.inflate(this, fallbackSize, mainExecutor) { contentView ->
                        if (contentView != null) {
                            applyInflatedView(index, contentView)
                        }
                    }
                } catch (_: Exception) {
                }
            }
            try {
                suggestion.inflate(this, wrapSize, mainExecutor) { contentView ->
                    if (!inlineAutofill.canApplyInflatedChip(gen) || topBar !== bar) {
                        return@inflate
                    }
                    if (contentView != null) {
                        applyInflatedView(index, contentView)
                    } else {
                        inflateFallback()
                    }
                }
            } catch (_: Exception) {
                inflateFallback()
            }
        }

        for ((index, suggestion) in suggestions.withIndex()) {
            inflateWithFallback(index, suggestion)
        }
    }

    // -------------------------------------------------------------------------
    // Observers, Settings & Panels
    // -------------------------------------------------------------------------

    private fun bindObservers() {
        settingsJob?.cancel()
        settingsJob = scope.launch {
            app.settingsRepository.settings.collectLatest { s ->
                applySettings(s)
            }
        }

        dictReadyJob?.cancel()
        dictReadyJob = scope.launch {
            app.dictionariesReady.collectLatest { ready ->
                if (ready) {
                    refreshSuggestions()
                }
            }
        }

        snippetsJob?.cancel()
        snippetsJob = scope.launch {
            app.snippets.collectLatest {
                if (activePanel == ActivePanel.CLIPBOARD) {
                    renderClipboardPanel()
                }
                if (isInputViewShown) {
                    refreshSuggestions()
                }
            }
        }

        otpBusJob?.cancel()
        otpBusJob = scope.launch {
            OtpInboxBus.latestOtp.collectLatest { event ->
                if (event != null) {
                    val ageMs = System.currentTimeMillis() - event.timestampMs
                    onLiveOtpDetected(event, fromLiveArrival = ageMs in -5_000L..15_000L)
                }
            }
        }

        voiceObserverJob?.cancel()
        voiceObserverJob = scope.launch {
            launch {
                recorder.amplitude.collect { amp ->
                    if (isVoiceRecording) {
                        topBar?.pushVoiceAmplitude(amp)
                        voicePanel?.takeIf { it.isShown }?.pushAmplitude(amp)
                    }
                }
            }
            launch {
                recorder.elapsedMs.collect { ms ->
                    if (isVoiceRecording && !isVoiceFinalizing && voicePanel?.isShown == true) {
                        val secs = ms / 1000L
                        val liveMode = app.settingsRepository.settings.value.liveStreamingDictation
                        val modeTag = if (liveMode) "Live" else "Recording"
                        voicePanel?.setStatus("$modeTag · %d:%02d  (tap stop to finish)".format(secs / 60, secs % 60))
                    }
                }
            }
            launch {
                app.transcriptionEngine.state.collectLatest { st ->
                    if (isVoiceRecording || isVoiceFinalizing) {
                        when (st) {
                            EngineState.LOADING -> {
                                topBar?.setVoiceStatus("Loading…")
                                voicePanel?.setStatus("Loading Cohere Transcribe 2 Nano…")
                            }
                            EngineState.TRANSCRIBING -> if (isVoiceFinalizing) {
                                topBar?.setVoiceStatus("Finalizing…")
                                voicePanel?.setStatus("Finalizing transcript…")
                            }
                            else -> Unit
                        }
                    }
                }
            }
        }
    }

    private fun applySettings(s: AppSettings) {
        haptics.applySettings(s)

        rootContainer?.apply {
            widthPercent = s.keyboardWidthPercent
            alignment = s.keyboardAlignment
        }

        keyboardView?.apply {
            showNumberRow = s.showNumberRow
            heightPercent = s.keyboardHeightPercent
            swipeEnabled = s.swipeToTypeEnabled
            showKeyPreview = s.showKeyPreviewPopup
            longPressDelayMs = s.longPressDelayMs.toLong()
        }

        // Keep Clipboard/Emoji/Cursor panel heights synced cleanly with keyboard height %
        val panelHeightPx = (dp(254) * (s.keyboardHeightPercent / 100f)).toInt().coerceIn(dp(190), dp(310))
        clipboardPanel?.setPanelHeightPx(panelHeightPx)
        emojiPanel?.setPanelHeightPx(panelHeightPx)
        cursorPanel?.setPanelHeightPx(panelHeightPx)

        resizeBar?.render(s.keyboardHeightPercent, s.keyboardWidthPercent, s.keyboardAlignment)
        topBar?.setToolbarExpanded(s.toolbarExpanded)
        voicePanel?.updatePills(s.transcriptMode, s.language, s.liveStreamingDictation)

        if (s.screenshotToClipboard) {
            screenshotObserver?.startObserving()
        } else {
            screenshotObserver?.stopObserving()
        }
        if (s.smsOtpAutoDetect) {
            smsOtpObserver?.startObserving()
        } else {
            smsOtpObserver?.stopObserving()
        }

        if (::typingTracker.isInitialized) {
            typingTracker.setLoggingAllowed(isTrainingLoggingActive())
        }
        if (!s.trainingLoggingEnabled && ::voiceOutcomeTracker.isInitialized) {
            voiceOutcomeTracker.discardActive()
        }

        refreshSuggestions()
    }

    private fun toggleInlineResizeBar() {
        if (activePanel != ActivePanel.KEYBOARD) {
            switchPanel(ActivePanel.KEYBOARD)
        }
        setInlineResizeVisible(!resizeBarVisible)
    }

    private fun setInlineResizeVisible(visible: Boolean) {
        resizeBarVisible = visible
        resizeBar?.visibility = if (visible) View.VISIBLE else View.GONE
        topBar?.setResizeActive(visible)
        if (visible) {
            val s = app.settingsRepository.settings.value
            resizeBar?.render(s.keyboardHeightPercent, s.keyboardWidthPercent, s.keyboardAlignment)
        }
    }

    private fun switchPanel(panel: ActivePanel) {
        if (panel != ActivePanel.KEYBOARD && panel != ActivePanel.VOICE && (isVoiceRecording || isVoiceFinalizing)) {
            stopVoiceForManualTyping()
        }
        if (panel != ActivePanel.KEYBOARD && resizeBarVisible) {
            setInlineResizeVisible(false)
        }
        if (emojiSearchActive) {
            emojiSearchActive = false
            emojiSearchQuery.setLength(0)
            emojiSearchBar?.visibility = View.GONE
        }
        activePanel = panel
        overlayView?.clearAll()
        keyboardView?.visibility = if (panel == ActivePanel.KEYBOARD) View.VISIBLE else View.GONE
        clipboardPanel?.visibility = if (panel == ActivePanel.CLIPBOARD) View.VISIBLE else View.GONE
        emojiPanel?.visibility = if (panel == ActivePanel.EMOJI) View.VISIBLE else View.GONE
        cursorPanel?.visibility = if (panel == ActivePanel.CURSOR_EDIT) View.VISIBLE else View.GONE
        voicePanel?.visibility = if (panel == ActivePanel.VOICE) View.VISIBLE else View.GONE

        if (panel == ActivePanel.CLIPBOARD) {
            val captured = captureCurrentPrimaryClip(showQuickChip = false)
            if (!captured) {
                scheduleClipboardCaptureRetry(showQuickChip = false)
            }
            if (app.settingsRepository.settings.value.screenshotToClipboard) {
                screenshotObserver?.scanRecentScreenshotsAsync(maxAgeMs = 120_000L)
            }
            renderClipboardPanel()
        }
        if (panel == ActivePanel.CURSOR_EDIT) {
            cursorPanel?.resetSelectMode()
        }
        topBar?.setActivePanel(panel)
    }

    private fun renderClipboardPanel() {
        clipboardPanel?.render(
            entries = app.clipboardHistoryStore.getAll(),
            snippets = app.snippets.value
        ) { entry ->
            app.clipboardHistoryStore.resolveImageFile(entry)
        }
    }

    // -------------------------------------------------------------------------
    // Tap Typing, Autocorrect, Swipe-to-Type, Backspace & Gestures
    // -------------------------------------------------------------------------

    private fun handleTextKey(text: String, tapMetrics: TapKeyMetrics? = null) {
        if (emojiSearchActive) {
            emojiSearchQuery.append(text.lowercase())
            if (keyboardView?.shiftState == ShiftState.SHIFTED) {
                keyboardView?.shiftState = ShiftState.OFF
            }
            refreshEmojiSearchResults()
            return
        }

        if (isVoiceRecording || isVoiceFinalizing) {
            stopVoiceForManualTyping()
        }

        val ic = currentInputConnection ?: return
        hasTypedInCurrentField = true
        voiceOutcomeTracker.onUserTyped(text.length)
        topBar?.clearQuickClipboard()
        inlineAutofill.onClearedByUserTyping()
        topBar?.clearInlineAutofillViews()
        clearTransientUndoState()

        val eligibleForComposing = fieldPolicy.allowComposing
        val singleChar = if (text.length == 1) text[0] else null

        // Typing-time fallback re-attach:
        // 1) Attach contiguous email/handle/phone prefix before cursor (e.g. "j." + "d", "j.doe" + "@", "987" + "6")
        // 2) Or re-attach existing alphabetic word at cursor (e.g. "develop|" + "m" -> "developm")
        if (eligibleForComposing && wordComposer.isEmpty && singleChar != null) {
            val before = ic.getTextBeforeCursor(MAX_WORD_SCAN_CHARS, 0)
            val structuredBefore = WordComposer.extractStructuredTokenBeforeCursor(before)
            val attachStructured = structuredBefore != null && (
                fieldPolicy.isEmailField ||
                    fieldPolicy.isPhoneOrNumberField ||
                    singleChar == '@' ||
                    structuredBefore.contains('@') ||
                    (structuredBefore.any { it == '.' || it == '_' || it == '+' } &&
                        app.dictionaryEngine.hasStructuredPersonalPrefix(structuredBefore + singleChar)) ||
                    (structuredBefore.all { WordComposer.isPhoneChar(it) } &&
                        (singleChar.isDigit() || singleChar == '-'))
                )
            if (attachStructured) {
                wordComposer.startDetachedWord(structuredBefore!!)
            } else if (fieldPolicy.useIcComposingSpan &&
                (singleChar.isLetter() || WordComposer.isApostrophe(singleChar))
            ) {
                val after = ic.getTextAfterCursor(MAX_WORD_SCAN_CHARS, 0)
                val boundary = WordComposer.findWordAtCursor(
                    textBeforeCursor = before,
                    textAfterCursor = after,
                    cursorPos = -1,
                    includeTrailingApostrophe = singleChar.isLetter()
                )
                if (boundary != null) {
                    wordComposer.attachExisting(boundary, attachedToIc = false)
                }
            }
        }

        val isStandardWordChar = singleChar != null && (
            singleChar.isLetter() ||
                (WordComposer.isApostrophe(singleChar) && wordComposer.isNotEmpty && wordComposer.cursorOffset > 0)
            )
        val isStructuredChar = singleChar != null && WordComposer.shouldContinueStructuredToken(
            currentBuffer = wordComposer.word,
            ch = singleChar,
            isEmailField = fieldPolicy.isEmailField,
            isPhoneOrNumberField = fieldPolicy.isPhoneOrNumberField,
            hasLearnedStructuredPrefix = { prefix -> app.dictionaryEngine.hasStructuredPersonalPrefix(prefix) }
        )

        if (eligibleForComposing && singleChar != null && (isStandardWordChar || isStructuredChar)) {
            punctuationAutoSpacer.reset()
            activeRevertRecord = null
            if (wordComposer.isEmpty) {
                calibrationTaps.startWord()
            }
            if (isTouchLearningActive() && tapMetrics != null && singleChar.isLetter()) {
                calibrationTaps.onLetterTap(singleChar, tapMetrics.dx, tapMetrics.dy)
            } else {
                calibrationTaps.markUntracked()
            }
            if (isTrainingLoggingActive()) {
                refreshTypingKeyboardMetrics()
                typingTracker.onWordCharTyped(text, tapMetrics)
            }
            val startsAsNumericOrPhone = singleChar.isDigit() || singleChar == '+'
            if (wordComposer.isEmpty) {
                val startOff = if (lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd) {
                    lastKnownSelStart
                } else {
                    -1
                }
                val attachToIc = fieldPolicy.useIcComposingSpan && !startsAsNumericOrPhone
                wordComposer.startNewWord(text, startOffset = startOff, attachedToIc = attachToIc)
                markImeEdit()
                if (attachToIc) {
                    ic.setComposingText(wordComposer.word, 1)
                } else {
                    ic.commitText(text, 1)
                }
            } else if (wordComposer.isCursorAtEnd) {
                if (wordComposer.attachedToIc) {
                    wordComposer.insertAtCursor(text)
                    markImeEdit()
                    ic.setComposingText(wordComposer.word, 1)
                } else {
                    val keepDetached = !fieldPolicy.useIcComposingSpan ||
                        startsAsNumericOrPhone ||
                        wordComposer.word.any { !WordComposer.isWordBodyChar(it) } ||
                        !WordComposer.isWordBodyChar(singleChar)
                    if (keepDetached) {
                        wordComposer.insertAtCursor(text)
                        markImeEdit()
                        ic.commitText(text, 1)
                    } else {
                        val oldBeforeLen = wordComposer.charsBeforeCursor
                        wordComposer.insertAtCursor(text)
                        wordComposer.attachedToIc = true
                        markImeEdit()
                        ic.beginBatchEdit()
                        ic.deleteSurroundingText(oldBeforeLen, 0)
                        ic.setComposingText(wordComposer.word, 1)
                        ic.endBatchEdit()
                    }
                }
            } else {
                // Mid-word edit: commit the single char at exact cursor position and re-attach composing span
                val prevStart = wordComposer.wordStartOffset
                val wasAttached = wordComposer.attachedToIc
                wordComposer.insertAtCursor(text)
                markImeEdit()
                ic.beginBatchEdit()
                if (wasAttached) {
                    ic.finishComposingText()
                }
                ic.commitText(text, 1)
                var reattached = false
                if (prevStart >= 0 && fieldPolicy.useIcComposingSpan) {
                    reattached = try {
                        ic.setComposingRegion(prevStart, prevStart + wordComposer.length)
                    } catch (_: Exception) {
                        false
                    }
                }
                ic.endBatchEdit()
                wordComposer.attachedToIc = reattached
            }
            if (keyboardView?.shiftState == ShiftState.SHIFTED) {
                keyboardView?.shiftState = ShiftState.OFF
            }
            refreshSuggestions()
            return
        }

        // Punctuation, digit, or password/URI/email field
        val settings = app.settingsRepository.settings.value
        val isSentenceOrClausePunct = text.length == 1 && text[0] in PunctuationAutoSpacer.AUTO_SPACE_PUNCTUATION
        val rawBefore = ic.getTextBeforeCursor(64, 0)?.toString().orEmpty()
        val beforeWordPart = if (wordComposer.isNotEmpty) {
            wordComposer.word.substring(0, wordComposer.charsBeforeCursor)
        } else {
            ""
        }
        val effectiveBefore = if (beforeWordPart.isNotEmpty() && !rawBefore.endsWith(beforeWordPart)) {
            rawBefore + beforeWordPart
        } else {
            rawBefore
        }
        val isSnippetPrefixLead = singleChar != null &&
            wordComposer.isEmpty &&
            singleChar in SnippetEngine.leadingPrefixChars(app.snippets.value) &&
            (rawBefore.isEmpty() ||
                rawBefore.endsWith('\n') ||
                (rawBefore.last().isWhitespace() &&
                    punctuationAutoSpacer.state == PunctuationAutoSpacer.AutoSpaceState.NONE))
        if (isSnippetPrefixLead) {
            punctuationAutoSpacer.reset()
            markImeEdit()
            ic.commitText(text, 1)
            if (keyboardView?.shiftState == ShiftState.SHIFTED) {
                keyboardView?.shiftState = ShiftState.OFF
            }
            updateAutoCapitalization()
            refreshSuggestions()
            return
        }
        val textAfter = ic.getTextAfterCursor(1, 0)
        val action = punctuationAutoSpacer.onNonWordKey(
            text = text,
            textBeforeCursor = effectiveBefore,
            hasComposing = wordComposer.isNotEmpty && wordComposer.isCursorAtEnd,
            autoSpaceEnabled = settings.autoSpaceAfterPunctuation,
            fieldEligible = fieldPolicy.isAutoSpaceEligibleField,
            textAfterCursor = textAfter
        )
        if (wordComposer.isNotEmpty && wordComposer.isCursorAtEnd) {
            commitComposingWithAutocorrect(
                trailing = action.textToCommit,
                allowAutocorrect = isSentenceOrClausePunct
            )
        } else {
            if (wordComposer.isNotEmpty) {
                if (wordComposer.attachedToIc) {
                    markImeEdit()
                    ic.finishComposingText()
                }
                wordComposer.clear()
                activeRevertRecord = null
            }
            if (action.deleteCharsBeforeCursor > 0) {
                markImeEdit()
                ic.deleteSurroundingText(action.deleteCharsBeforeCursor, 0)
            }
            markImeEdit()
            ic.commitText(action.textToCommit, 1)
        }

        if (keyboardView?.shiftState == ShiftState.SHIFTED) {
            keyboardView?.shiftState = ShiftState.OFF
        }
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun handleSpaceTap() {
        if (emojiSearchActive) {
            if (emojiSearchQuery.isNotEmpty() && emojiSearchQuery[emojiSearchQuery.length - 1] != ' ') {
                emojiSearchQuery.append(' ')
                refreshEmojiSearchResults()
            }
            return
        }

        if (isVoiceRecording || isVoiceFinalizing) {
            stopVoiceForManualTyping()
        }

        val ic = currentInputConnection ?: return
        topBar?.clearQuickClipboard()
        clearVoiceCommandUndoState()
        inlineAutofill.onClearedByUserTyping()
        topBar?.clearInlineAutofillViews()
        val settings = app.settingsRepository.settings.value
        val now = SystemClock.uptimeMillis()

        if (wordComposer.isNotEmpty) {
            if (wordComposer.isCursorMidWord) {
                // Splitting an existing word in the middle: finish composing and insert space at cursor
                lastSpaceTapMs = now
                markImeEdit()
                if (wordComposer.attachedToIc) {
                    ic.finishComposingText()
                }
                wordComposer.clear()
                activeRevertRecord = null
                ic.commitText(" ", 1)
                punctuationAutoSpacer.reset()
                updateAutoCapitalization()
                refreshSuggestions()
                return
            }
            lastSpaceTapMs = now
            commitComposingWithAutocorrect(trailing = " ", allowAutocorrect = true)
            punctuationAutoSpacer.reset()
            updateAutoCapitalization()
            refreshSuggestions()
            return
        }

        lastSwipe = null
        lastAutocorrect = null

        val before2 = ic.getTextBeforeCursor(2, 0)?.toString().orEmpty()
        if (punctuationAutoSpacer.onManualSpace(before2).consumeWithoutInserting) {
            lastSpaceTapMs = 0L
            updateAutoCapitalization()
            refreshSuggestions()
            return
        }

        // Double-space period conversion ("hello " + space -> "hello. ")
        if (settings.doubleSpacePeriod &&
            fieldPolicy.allowAutoApplyAutocorrect &&
            now - lastSpaceTapMs <= DOUBLE_SPACE_PERIOD_MS
        ) {
            if (before2.length == 2 && before2[1] == ' ' && before2[0].isLetterOrDigit()) {
                markImeEdit()
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
                lastSpaceTapMs = 0L
                punctuationAutoSpacer.markPunctuationAutoSpace()
                updateAutoCapitalization()
                refreshSuggestions()
                return
            }
        }

        lastSpaceTapMs = now
        markImeEdit()
        ic.commitText(" ", 1)
        punctuationAutoSpacer.reset()
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun handleEnterTap() {
        if (emojiSearchActive) {
            val topEmoji = emojiSearchBar?.firstMatchingEmoji()
            if (topEmoji != null) {
                insertEmojiFromSearch(topEmoji)
            } else {
                closeEmojiSearch(returnToEmojiGrid = false)
            }
            return
        }

        if (isVoiceRecording || isVoiceFinalizing) {
            stopVoiceForManualTyping()
        }

        val ic = currentInputConnection ?: return
        commitComposingBeforeNonWord()
        typingTracker.flushPending()
        finalizeActiveVoiceOutcome(VoiceOutcomeFinalizeReason.SUBMIT)
        punctuationAutoSpacer.reset()
        clearTransientUndoState()

        val imeOptions = currentInputEditorInfo?.imeOptions ?: 0
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        markImeEdit()
        if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun handleShiftTap() {
        val kb = keyboardView ?: return
        kb.shiftState = when (kb.shiftState) {
            ShiftState.OFF -> ShiftState.SHIFTED
            ShiftState.SHIFTED -> ShiftState.OFF
            ShiftState.CAPS_LOCK -> ShiftState.OFF
        }
    }

    private fun handleShiftDoubleTap() {
        keyboardView?.shiftState = ShiftState.CAPS_LOCK
    }

    private fun handleCursorStep(delta: Int) {
        if (delta == 0) return
        val keyCode = if (delta > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
        handleCursorNavKey(keyCode)
    }

    private fun handleCursorVerticalStep(delta: Int) {
        if (delta == 0) return
        val keyCode = if (delta > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
        handleCursorNavKey(keyCode)
    }

    private fun handleCursorNavKey(keyCode: Int) {
        if (isVoiceRecording || isVoiceFinalizing) {
            stopVoiceForManualTyping()
        }
        commitComposingBeforeNonWord()
        punctuationAutoSpacer.reset()
        clearTransientUndoState()
        sendNavKeyEvent(keyCode, shiftHeld = false)
    }

    private fun handleBackspaceTap() {
        if (emojiSearchActive) {
            if (emojiSearchQuery.isNotEmpty()) {
                emojiSearchQuery.deleteCharAt(emojiSearchQuery.length - 1)
                refreshEmojiSearchResults()
            }
            return
        }

        if (isVoiceRecording || isVoiceFinalizing) {
            stopVoiceForManualTyping()
        }

        val ic = currentInputConnection ?: return
        topBar?.clearQuickClipboard()
        clearVoiceCommandUndoState()

        // 1. Immediate Backspace Undo of last autocorrection + suppress re-autocorrect on subsequent Space!
        val ac = lastAutocorrect
        if (ac != null && wordComposer.isEmpty) {
            lastAutocorrect = null
            autocorrectHistory.removeMostRecent(ac.originalWord, ac.correctedWord)
            autocorrectHistory.suppressWordInSession(ac.originalWord)
            calibrationTaps.onAutocorrectReverted()
            activeRevertRecord = null
            punctuationAutoSpacer.reset()
            val deleteLen = ac.correctedWord.length + ac.trailingChar.length
            markImeEdit()
            ic.deleteSurroundingText(deleteLen, 0)
            if (isTrainingLoggingActive()) {
                typingTracker.onAutocorrectRevertedByBackspace(
                    originalWord = ac.originalWord,
                    correctedWord = ac.correctedWord
                )
            }
            if (fieldPolicy.allowLearning) {
                val nowMs = System.currentTimeMillis()
                app.dictionaryEngine.protectWordFromAutocorrect(ac.originalWord, nowMs)
                scope.launch { app.personalLanguageModelDb.protectWord(ac.originalWord, nowMs) }
            }
            wordComposer.startNewWord(
                text = ac.originalWord,
                startOffset = ac.wordStartOffset,
                autocorrectSuppressed = true
            )
            ic.setComposingText(ac.originalWord, 1)
            refreshSuggestions()
            return
        }

        // 2. Immediate 1-tap full-word delete right after a Swipe-to-Type word!
        val sw = lastSwipe
        if (sw != null && wordComposer.isEmpty) {
            lastSwipe = null
            markImeEdit()
            ic.deleteSurroundingText(sw.insertedLength, 0)
            if (isTrainingLoggingActive()) {
                typingTracker.onSwipeDeletedByBackspace()
            }
            voiceOutcomeTracker.onUserBackspace(sw.insertedLength)
            punctuationAutoSpacer.reset()
            updateAutoCapitalization()
            refreshSuggestions()
            return
        }

        // 3. Delete within active composing word (supports both end-of-word and mid-word edits!)
        if (wordComposer.isNotEmpty) {
            if (wordComposer.cursorOffset > 0) {
                punctuationAutoSpacer.reset()
                activeRevertRecord = null
                if (isTrainingLoggingActive()) {
                    typingTracker.onMidWordBackspace()
                }
                voiceOutcomeTracker.onUserBackspace(1)
                if (wordComposer.isCursorAtEnd) {
                    calibrationTaps.onBackspace()
                    val wasAttached = wordComposer.attachedToIc
                    wordComposer.deleteCharBeforeCursor()
                    markImeEdit()
                    if (wasAttached) {
                        if (wordComposer.isEmpty) {
                            ic.commitText("", 1)
                            wordComposer.clear()
                            updateAutoCapitalization()
                        } else {
                            ic.setComposingText(wordComposer.word, 1)
                        }
                    } else {
                        ic.deleteSurroundingText(1, 0)
                        if (wordComposer.isEmpty) {
                            wordComposer.clear()
                            updateAutoCapitalization()
                        }
                    }
                    refreshSuggestions()
                    return
                } else {
                    // Mid-word backspace: delete 1 char at cursor and re-attach remaining composing word
                    calibrationTaps.clear()
                    val prevStart = wordComposer.wordStartOffset
                    val wasAttached = wordComposer.attachedToIc
                    wordComposer.deleteCharBeforeCursor()
                    markImeEdit()
                    ic.beginBatchEdit()
                    if (wasAttached) {
                        ic.finishComposingText()
                    }
                    ic.deleteSurroundingText(1, 0)
                    var reattached = false
                    if (wordComposer.isNotEmpty && prevStart >= 0) {
                        reattached = try {
                            ic.setComposingRegion(prevStart, prevStart + wordComposer.length)
                        } catch (_: Exception) {
                            false
                        }
                    }
                    ic.endBatchEdit()
                    wordComposer.attachedToIc = reattached
                    if (wordComposer.isEmpty) {
                        wordComposer.clear()
                        updateAutoCapitalization()
                    }
                    refreshSuggestions()
                    return
                }
            } else {
                // Cursor is at offset 0 of a mid-word composing span: detach and delete char before word
                if (wordComposer.attachedToIc) {
                    markImeEdit()
                    ic.finishComposingText()
                }
                wordComposer.clear()
                activeRevertRecord = null
            }
        }

        // 4. Normal character / selection / emoji-safe surrogate deletion
        markImeEdit()
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            if (isTrainingLoggingActive()) {
                typingTracker.onPostCommitBackspace(isWholeWordDelete = selected.length > 1)
            }
            voiceOutcomeTracker.onUserBackspace(selected.length)
        } else {
            val before2 = ic.getTextBeforeCursor(2, 0)
            val delCount = if (before2 != null && before2.length == 2 &&
                Character.isLowSurrogate(before2[1]) &&
                Character.isHighSurrogate(before2[0])
            ) {
                2
            } else {
                1
            }
            ic.deleteSurroundingText(delCount, 0)
            if (isTrainingLoggingActive()) {
                typingTracker.onPostCommitBackspace(isWholeWordDelete = false)
            }
            voiceOutcomeTracker.onUserBackspace(delCount)
            if (!isVoiceRecording && fieldPolicy.useIcComposingSpan) {
                val updatedPos = if (lastKnownSelStart >= delCount && lastKnownSelStart == lastKnownSelEnd) {
                    lastKnownSelStart - delCount
                } else {
                    -1
                }
                if (updatedPos >= 0) {
                    lastKnownSelStart = updatedPos
                    lastKnownSelEnd = updatedPos
                }
                tryAttachWordAtCursor(ic, cursorPos = updatedPos)
            }
        }
        punctuationAutoSpacer.reset()
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun handleBackspaceWordDelete() {
        if (emojiSearchActive) {
            emojiSearchQuery.setLength(0)
            refreshEmojiSearchResults()
            return
        }

        if (isVoiceRecording || isVoiceFinalizing) {
            stopVoiceForManualTyping()
        }

        val ic = currentInputConnection ?: return
        clearTransientUndoState()

        markImeEdit()
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            if (wordComposer.isNotEmpty) {
                if (wordComposer.attachedToIc) {
                    ic.finishComposingText()
                }
                wordComposer.clear()
            }
            activeRevertRecord = null
            ic.commitText("", 1)
            punctuationAutoSpacer.reset()
            updateAutoCapitalization()
            refreshSuggestions()
            return
        }

        // Detach composing without learning the half-typed word we are about to delete
        if (wordComposer.isNotEmpty) {
            if (wordComposer.attachedToIc) {
                ic.finishComposingText()
            }
            wordComposer.clear()
        }
        activeRevertRecord = null

        val before = ic.getTextBeforeCursor(96, 0)?.toString().orEmpty()
        val toDelete = BackspaceWordDeleter.countCharsToDeleteForWord(before)
        if (toDelete > 0) {
            ic.deleteSurroundingText(toDelete, 0)
            if (isTrainingLoggingActive()) {
                typingTracker.onPostCommitBackspace(isWholeWordDelete = true)
            }
            voiceOutcomeTracker.onUserBackspace(toDelete)
        }
        punctuationAutoSpacer.reset()
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun handleSwipeCompleted(
        normalizedPath: List<SwipePoint>,
        timedPath: List<SwipePointLog> = emptyList(),
        appendTrailingSpace: Boolean = false
    ) {
        // Allow swipe everywhere EXCEPT true password fields!
        if (fieldPolicy.isPasswordField) return
        if (normalizedPath.size < 2) return

        if (isVoiceRecording || isVoiceFinalizing) {
            stopVoiceForManualTyping()
        }

        // Decode FIRST before touching InputConnection or composing buffer so a failed/invalid swipe
        // NEVER emits a stray space or destroys active composing text!
        val scoredRaw = app.swipeDecoder.decodeWithScores(normalizedPath, limit = 3)
            .filter { it.word.isNotBlank() }
        val rawCandidates = scoredRaw.map { it.word.trim() }
        if (rawCandidates.isEmpty()) return

        if (emojiSearchActive) {
            val swipedQuery = rawCandidates.first().lowercase()
            if (emojiSearchQuery.isNotEmpty() && emojiSearchQuery[emojiSearchQuery.length - 1] != ' ') {
                emojiSearchQuery.append(' ')
            }
            emojiSearchQuery.append(swipedQuery)
            refreshEmojiSearchResults()
            return
        }

        val ic = currentInputConnection ?: return
        topBar?.clearQuickClipboard()
        clearVoiceCommandUndoState()
        inlineAutofill.onClearedByUserTyping()
        topBar?.clearInlineAutofillViews()

        commitComposingBeforeNonWord()
        lastAutocorrect = null

        val shift = keyboardView?.shiftState ?: ShiftState.OFF
        val casedCandidates = rawCandidates.map { w -> applyShiftToWord(w, shift) }
        val topWord = casedCandidates.firstOrNull()?.trim().orEmpty()
        if (topWord.isEmpty()) return

        val before = ic.getTextBeforeCursor(1, 0)
        val needsSpace = !before.isNullOrEmpty() &&
            !before[0].isWhitespace() &&
            before[0] !in charArrayOf('(', '[', '{', '"', '\'', '\n', '/')
        val inserted = buildString {
            if (needsSpace) append(' ')
            append(topWord)
            if (appendTrailingSpace) append(' ')
        }

        markImeEdit()
        ic.commitText(inserted, 1)

        if (shift == ShiftState.SHIFTED) {
            keyboardView?.shiftState = ShiftState.OFF
        }

        val (prevWord, prevPrevWord) = extractPreviousTokensBeforeCurrent(ic, skipChars = inserted.length)
        recordWordIntoLm(topWord, prevWord, explicitlyProtected = false, prevPrevWord = prevPrevWord)
        voiceOutcomeTracker.onUserTyped(inserted.length)
        if (isTrainingLoggingActive()) {
            refreshTypingKeyboardMetrics()
            val logCands = scoredRaw.take(3).map { c ->
                CandidateScoreLog(applyShiftToWord(c.word.trim(), shift), c.score)
            }
            typingTracker.onSwipeCommitted(
                committedWord = topWord,
                candidates = logCands,
                rawSwipePath = timedPath,
                prevWords = buildPrevWordsList(prevWord, prevPrevWord)
            )
        }

        lastSwipe = LastSwipe(
            insertedLength = inserted.length,
            leadingSpaceAdded = needsSpace,
            candidates = casedCandidates
        )
        punctuationAutoSpacer.reset()

        // Populate 3-slot prediction bar with swipe candidates (2nd | 1st | 3rd) + contextual emoji pill
        currentSuggestions = PredictionBarSuggestions(
            left = casedCandidates.getOrElse(1) { "" },
            center = casedCandidates.getOrElse(0) { "" },
            right = casedCandidates.getOrElse(2) { "" },
            autoApplyCenter = false,
            emojiSuggestion = EmojiCatalog.recommendForWord(topWord).orEmpty()
        )
        topBar?.setPredictions(currentSuggestions, app.settingsRepository.settings.value.predictionsEnabled)
        updateAutoCapitalization()
    }

    private fun openEmojiSearch() {
        commitComposingBeforeNonWord()
        clearTransientUndoState()
        setInlineResizeVisible(false)
        // Switch panel host back to QWERTY keyboard so user can type into the internal search buffer
        activePanel = ActivePanel.KEYBOARD
        overlayView?.clearAll()
        keyboardView?.resetPageToQwerty()
        keyboardView?.shiftState = ShiftState.OFF
        keyboardView?.visibility = View.VISIBLE
        clipboardPanel?.visibility = View.GONE
        emojiPanel?.visibility = View.GONE
        cursorPanel?.visibility = View.GONE
        voicePanel?.visibility = View.GONE
        topBar?.setActivePanel(ActivePanel.EMOJI)

        emojiSearchActive = true
        emojiSearchQuery.setLength(0)
        emojiSearchBar?.visibility = View.VISIBLE
        refreshEmojiSearchResults()
    }

    private fun closeEmojiSearch(returnToEmojiGrid: Boolean) {
        val wasActive = emojiSearchActive
        emojiSearchActive = false
        emojiSearchQuery.setLength(0)
        emojiSearchBar?.visibility = View.GONE
        if (wasActive && returnToEmojiGrid) {
            switchPanel(ActivePanel.EMOJI)
        } else if (wasActive) {
            topBar?.setActivePanel(ActivePanel.KEYBOARD)
            updateAutoCapitalization()
            refreshSuggestions()
        }
    }

    private fun refreshEmojiSearchResults() {
        val recents = emojiPanel?.getRecentEmojis().orEmpty()
        emojiSearchBar?.render(emojiSearchQuery.toString(), recents)
    }

    private fun insertEmojiFromSearch(emoji: String) {
        val ic = currentInputConnection ?: return
        emojiPanel?.recordRecentEmoji(emoji)
        markImeEdit()
        ic.commitText(emoji, 1)
        clearTransientUndoState()
        punctuationAutoSpacer.reset()
        if (emojiSearchQuery.isEmpty()) {
            refreshEmojiSearchResults()
        }
    }

    private fun handleEmojiSuggestionTap(emoji: String) {
        val ic = currentInputConnection ?: return
        topBar?.clearQuickClipboard()
        emojiPanel?.recordRecentEmoji(emoji)

        if (wordComposer.isNotEmpty) {
            val raw = wordComposer.word
            val wasAttached = wordComposer.attachedToIc
            val beforeLen = wordComposer.charsBeforeCursor
            val afterLen = wordComposer.charsAfterCursor
            val (prevWord, prevPrevWord) = extractPreviousTokensBeforeCurrent(ic, skipChars = beforeLen)
            val wordToCommit = if (currentSuggestions.autoApplyCenter && currentSuggestions.center.isNotEmpty()) {
                currentSuggestions.center
            } else {
                raw
            }
            wordComposer.clear()
            activeRevertRecord = null
            markImeEdit()
            if (wasAttached) {
                ic.commitText("$wordToCommit $emoji ", 1)
            } else {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(beforeLen, afterLen)
                ic.commitText("$wordToCommit $emoji ", 1)
                ic.endBatchEdit()
            }
            recordWordIntoLm(wordToCommit, prevWord, explicitlyProtected = false, prevPrevWord = prevPrevWord)
        } else {
            val before = ic.getTextBeforeCursor(1, 0)
            val needsLeading = !before.isNullOrEmpty() && !before[0].isWhitespace()
            val textOut = if (needsLeading) " $emoji " else "$emoji "
            markImeEdit()
            ic.commitText(textOut, 1)
        }

        punctuationAutoSpacer.markWordAutoSpace()
        clearTransientUndoState()
        if (keyboardView?.shiftState == ShiftState.SHIFTED) {
            keyboardView?.shiftState = ShiftState.OFF
        }
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun handleSuggestionTap(slotIndex: Int, word: String) {
        if (emojiSearchActive) return
        val ic = currentInputConnection ?: return
        topBar?.clearQuickClipboard()
        clearVoiceCommandUndoState()

        // Case 0: Inline Quick-Math or Prefix-Triggered Snippet chip (strictly explicit 1-tap!)
        val special = activeSpecialBarAction
        if (special != null) {
            when (special) {
                is SpecialBarAction.Math -> {
                    if (slotIndex == 1) {
                        replaceTrailingTokenInEditor(
                            ic = ic,
                            tokenToReplace = special.evaluation.rawToken,
                            replacement = special.evaluation.formattedResult
                        )
                        return
                    } else if (slotIndex == 2 && special.evaluation.triggerMode == MathTriggerMode.TRAILING_EQUALS) {
                        appendAfterTrailingTokenInEditor(ic, special.evaluation.formattedResult)
                        return
                    }
                }
                is SpecialBarAction.Snippet -> {
                    val picked = when (slotIndex) {
                        1 -> special.primary
                        0 -> special.alternatives.getOrNull(0)
                        2 -> special.alternatives.getOrNull(1)
                        else -> null
                    }
                    if (picked != null) {
                        val expandedNow = SnippetEngine.expandTemplate(picked.entry.expansion)
                        val prevWords = if (isTrainingLoggingActive()) {
                            val (p1, p2) = extractPreviousTokensBeforeCurrent(ic, skipChars = special.matchedToken.length)
                            buildPrevWordsList(p1, p2)
                        } else {
                            emptyList()
                        }
                        replaceTrailingTokenInEditor(
                            ic = ic,
                            tokenToReplace = special.matchedToken,
                            replacement = expandedNow
                        )
                        if (isTrainingLoggingActive()) {
                            refreshTypingKeyboardMetrics()
                            typingTracker.onSnippetExpanded(special.matchedToken, expandedNow, prevWords)
                        }
                        return
                    }
                }
            }
        }

        // Case 1: Swapping a just-swiped word with candidate #2 or #3
        val sw = lastSwipe
        if (sw != null && wordComposer.isEmpty) {
            val replacement = if (sw.leadingSpaceAdded) " $word" else word
            markImeEdit()
            ic.deleteSurroundingText(sw.insertedLength, 0)
            ic.commitText(replacement, 1)
            lastSwipe = sw.copy(insertedLength = replacement.length)
            val (prev, prevPrev) = extractPreviousTokensBeforeCurrent(ic, skipChars = replacement.length)
            recordWordIntoLm(word, prev, explicitlyProtected = false, prevPrevWord = prevPrev)
            if (isTrainingLoggingActive()) {
                typingTracker.onSwipeCandidateSwapped(word)
            }
            refreshSuggestions()
            return
        }

        // Case 2: Completing, correcting, or reverting an active/re-attached composing word
        if (wordComposer.isNotEmpty) {
            val originalRaw = wordComposer.word
            val wasAttached = wordComposer.attachedToIc
            val beforeLen = wordComposer.charsBeforeCursor
            val afterLen = wordComposer.charsAfterCursor
            val isRevertTap = slotIndex == 0 &&
                currentSuggestions.isLeftRevertChip &&
                currentSuggestions.revertOriginalWord.isNotEmpty()
            val tappedVerbatimLeft = slotIndex == 0 && word.equals(originalRaw, ignoreCase = true)
            val (prevWord, prevPrevWord) = extractPreviousTokensBeforeCurrent(ic, skipChars = beforeLen)

            val textAfterFull = ic.getTextAfterCursor(afterLen + 2, 0)?.toString().orEmpty()
            val charAfterWord = textAfterFull.getOrNull(afterLen)
            val alreadyHasSpaceOrPunctAfter = charAfterWord != null &&
                (charAfterWord.isWhitespace() || charAfterWord in PunctuationAutoSpacer.AUTO_SPACE_PUNCTUATION)
            val appendTrailingSpace = fieldPolicy.appendTrailingSpaceOnSuggestionTap && !alreadyHasSpaceOrPunctAfter
            val textOut = if (appendTrailingSpace) "$word " else word

            val matchedRevert = activeRevertRecord
            wordComposer.clear()
            activeRevertRecord = null
            markImeEdit()
            if (wasAttached) {
                ic.commitText(textOut, 1)
            } else {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(beforeLen, afterLen)
                ic.commitText(textOut, 1)
                ic.endBatchEdit()
            }
            if (appendTrailingSpace) {
                punctuationAutoSpacer.markWordAutoSpace()
            } else {
                punctuationAutoSpacer.reset()
            }
            clearTransientUndoState()

            val suggestionsSnapshot = currentSuggestions
            if (isRevertTap) {
                matchedRevert?.let { autocorrectHistory.remove(it) }
                autocorrectHistory.suppressWordInSession(word)
                recordWordIntoLm(word, prevWord, explicitlyProtected = true, prevPrevWord = prevPrevWord)
                if (isTrainingLoggingActive()) {
                    refreshTypingKeyboardMetrics()
                    typingTracker.onAutocorrectRevertedByChip(
                        originalWord = word,
                        correctedWord = originalRaw,
                        prevWords = buildPrevWordsList(prevWord, prevPrevWord)
                    )
                }
            } else if (tappedVerbatimLeft) {
                autocorrectHistory.suppressWordInSession(word)
                recordWordIntoLm(word, prevWord, explicitlyProtected = true, prevPrevWord = prevPrevWord)
                if (isTrainingLoggingActive()) {
                    refreshTypingKeyboardMetrics()
                    val logCands = app.dictionaryEngine.topScoredCandidatesForLog(
                        rawInput = originalRaw,
                        suggestions = suggestionsSnapshot,
                        previousWord = prevWord
                    ).map { CandidateScoreLog(it.word, it.score) }
                    typingTracker.onSuggestionSelected(
                        rawTyped = originalRaw,
                        selectedWord = word,
                        candidates = logCands,
                        prevWords = buildPrevWordsList(prevWord, prevPrevWord),
                        wasNextWordPrediction = false
                    )
                }
            } else {
                recordWordIntoLm(word, prevWord, explicitlyProtected = false, prevPrevWord = prevPrevWord)
                if (isTrainingLoggingActive()) {
                    refreshTypingKeyboardMetrics()
                    val logCands = app.dictionaryEngine.topScoredCandidatesForLog(
                        rawInput = originalRaw,
                        suggestions = suggestionsSnapshot,
                        previousWord = prevWord
                    ).map { CandidateScoreLog(it.word, it.score) }
                    typingTracker.onSuggestionSelected(
                        rawTyped = originalRaw,
                        selectedWord = word,
                        candidates = logCands,
                        prevWords = buildPrevWordsList(prevWord, prevPrevWord),
                        wasNextWordPrediction = false
                    )
                }
            }
            voiceOutcomeTracker.onUserTyped(word.length)
            if (keyboardView?.shiftState == ShiftState.SHIFTED) {
                keyboardView?.shiftState = ShiftState.OFF
            }
            updateAutoCapitalization()
            refreshSuggestions()
            return
        }

        // Case 3: Next-word prediction tap
        val before = ic.getTextBeforeCursor(1, 0)
        val needsLeading = !before.isNullOrEmpty() && !before[0].isWhitespace()
        val (prevWord, prevPrevWord) = extractPreviousTokensBeforeCurrent(ic, skipChars = 0)
        val textOut = if (needsLeading) " $word " else "$word "
        markImeEdit()
        ic.commitText(textOut, 1)
        punctuationAutoSpacer.markWordAutoSpace()
        clearTransientUndoState()

        recordWordIntoLm(word, prevWord, explicitlyProtected = false, prevPrevWord = prevPrevWord)
        voiceOutcomeTracker.onUserTyped(word.length)
        if (isTrainingLoggingActive()) {
            refreshTypingKeyboardMetrics()
            val logCands = app.dictionaryEngine.topScoredCandidatesForLog(
                rawInput = "",
                suggestions = currentSuggestions,
                previousWord = prevWord
            ).map { CandidateScoreLog(it.word, it.score) }
            typingTracker.onSuggestionSelected(
                rawTyped = "",
                selectedWord = word,
                candidates = logCands,
                prevWords = buildPrevWordsList(prevWord, prevPrevWord),
                wasNextWordPrediction = true
            )
        }
        if (keyboardView?.shiftState == ShiftState.SHIFTED) {
            keyboardView?.shiftState = ShiftState.OFF
        }
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun handleSuggestionForget(word: String) {
        if (activeSpecialBarAction != null) return
        val cleaned = word.trim()
        if (cleaned.isEmpty()) return
        app.dictionaryEngine.forgetWord(cleaned)
        scope.launch {
            app.personalLanguageModelDb.forgetWord(cleaned)
            app.rebuildSwipeTemplatesAsync()
        }
        topBar?.showTransientFeedback("Forgot '$cleaned'")
        refreshSuggestions()
    }

    private fun commitComposingWithAutocorrect(trailing: String, allowAutocorrect: Boolean) {
        val ic = currentInputConnection ?: return
        val raw = wordComposer.word
        val wasAttached = wordComposer.attachedToIc
        val rawWordStart = wordComposer.wordStartOffset
        val charsBefore = wordComposer.charsBeforeCursor
        val wordStart = when {
            rawWordStart >= 0 -> rawWordStart
            lastKnownSelStart >= charsBefore && lastKnownSelStart == lastKnownSelEnd -> lastKnownSelStart - charsBefore
            else -> -1
        }
        val wasModified = wordComposer.modifiedSinceAttach
        if (raw.isEmpty()) {
            wordComposer.clear()
            activeRevertRecord = null
            markImeEdit()
            ic.commitText(trailing, 1)
            return
        }

        val settings = app.settingsRepository.settings.value
        val (prevWord, prevPrevWord) = extractPreviousTokensBeforeCurrent(ic, skipChars = charsBefore)
        val sessionSuppressed = autocorrectHistory.isSuppressedInSession(raw)
        val hasSpecialChip = activeSpecialBarAction != null
        val effectiveAcEnabled = settings.autocorrectEnabled &&
            fieldPolicy.allowAutoApplyAutocorrect &&
            !wordComposer.autocorrectSuppressed &&
            !sessionSuppressed &&
            !hasSpecialChip

        // Recompute fresh suggestions right at commit time so rapid typing never uses stale candidates
        val fresh = app.dictionaryEngine.suggestForComposing(
            rawInput = raw,
            previousWord = prevWord,
            autocorrectEnabled = effectiveAcEnabled,
            preferStructuredTokens = fieldPolicy.preferStructuredTokens,
            prevPrevWord = prevPrevWord
        )
        currentSuggestions = fresh

        val shouldReplace = wordComposer.shouldAutoApplyAutocorrect(
            allowAutocorrect = allowAutocorrect,
            autocorrectEnabled = settings.autocorrectEnabled && fieldPolicy.allowAutoApplyAutocorrect,
            candidateAutoApply = fresh.autoApplyCenter,
            candidateWord = fresh.center,
            sessionSuppressed = sessionSuppressed
        )

        wordComposer.clear()
        activeRevertRecord = null

        val logCands = if (isTrainingLoggingActive()) {
            app.dictionaryEngine.topScoredCandidatesForLog(
                rawInput = raw,
                suggestions = fresh,
                previousWord = prevWord
            ).map { CandidateScoreLog(it.word, it.score) }
        } else {
            emptyList()
        }
        val prevWordsList = if (isTrainingLoggingActive()) buildPrevWordsList(prevWord, prevPrevWord) else emptyList()

        markImeEdit()
        if (shouldReplace) {
            val replacement = fresh.center
            if (wasAttached) {
                ic.commitText(replacement + trailing, 1)
            } else {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(raw.length, 0)
                ic.commitText(replacement + trailing, 1)
                ic.endBatchEdit()
            }
            lastAutocorrect = LastAutocorrect(
                originalWord = raw,
                correctedWord = replacement,
                trailingChar = trailing,
                wordStartOffset = wordStart
            )
            autocorrectHistory.record(
                originalWord = raw,
                committedWord = replacement,
                previousWord = prevWord,
                approxStartOffset = wordStart
            )
            recordWordIntoLm(replacement, prevWord, explicitlyProtected = false, prevPrevWord = prevPrevWord)
            commitCalibrationWord(raw, replacement)
            if (isTrainingLoggingActive()) {
                refreshTypingKeyboardMetrics()
                typingTracker.onTapWordCommitted(
                    rawTyped = raw,
                    committedWord = replacement,
                    autocorrectApplied = true,
                    candidates = logCands,
                    prevWords = prevWordsList
                )
            }
        } else {
            if (wasAttached) {
                ic.commitText(raw + trailing, 1)
            } else {
                ic.commitText(trailing, 1)
            }
            lastAutocorrect = null
            if (wasModified) {
                commitCalibrationWord(raw, raw)
                recordWordIntoLm(raw, prevWord, explicitlyProtected = false, prevPrevWord = prevPrevWord)
                if (isTrainingLoggingActive()) {
                    refreshTypingKeyboardMetrics()
                    typingTracker.onTapWordCommitted(
                        rawTyped = raw,
                        committedWord = raw,
                        autocorrectApplied = false,
                        candidates = logCands,
                        prevWords = prevWordsList
                    )
                }
            }
        }
    }

    private fun commitComposingBeforeNonWord() {
        val ic = currentInputConnection
        if (wordComposer.isEmpty) {
            // Even when composer was empty (e.g. user finished typing an email across punctuation splits),
            // learn a valid structured token immediately before cursor on Enter/Action.
            if (ic != null && hasTypedInCurrentField && fieldPolicy.allowLearning) {
                val structured = WordComposer.extractStructuredTokenBeforeCursor(ic.getTextBeforeCursor(80, 0))
                if (structured != null && DictionaryEngine.isStructuredPersonalToken(DictionaryEngine.normalizeToken(structured))) {
                    recordWordIntoLm(structured, null, explicitlyProtected = false)
                }
            }
            return
        }
        val raw = wordComposer.word
        val wasAttached = wordComposer.attachedToIc
        val charsBefore = wordComposer.charsBeforeCursor
        val wasModified = wordComposer.modifiedSinceAttach
        wordComposer.clear()
        activeRevertRecord = null
        if (ic != null) {
            val (prev, prevPrev) = if (wasModified) {
                extractPreviousTokensBeforeCurrent(ic, skipChars = charsBefore)
            } else {
                null to null
            }
            if (wasAttached) {
                markImeEdit()
                ic.finishComposingText()
            }
            if (wasModified) {
                commitCalibrationWord(raw, raw)
                recordWordIntoLm(raw, prev, explicitlyProtected = false, prevPrevWord = prevPrev)
                if (isTrainingLoggingActive()) {
                    refreshTypingKeyboardMetrics()
                    val logCands = app.dictionaryEngine.topScoredCandidatesForLog(
                        rawInput = raw,
                        suggestions = currentSuggestions,
                        previousWord = prev
                    ).map { CandidateScoreLog(it.word, it.score) }
                    typingTracker.onTapWordCommitted(
                        rawTyped = raw,
                        committedWord = raw,
                        autocorrectApplied = false,
                        candidates = logCands,
                        prevWords = buildPrevWordsList(prev, prevPrev)
                    )
                }
            }
        }
    }

    /**
     * Learns the active typed word, email, or phone number when the user leaves/submits a field
     * without pressing Space or Enter (e.g. typing a phone number and tapping "Send OTP", or typing
     * an email and tapping "Continue"). Strictly skipped on password and incognito fields.
     */
    private fun learnActiveTokenOnFieldEnd() {
        if (!fieldPolicy.allowLearning || !hasTypedInCurrentField) return
        val ic = currentInputConnection
        if (wordComposer.isNotEmpty && wordComposer.modifiedSinceAttach) {
            val raw = wordComposer.word
            val charsBefore = wordComposer.charsBeforeCursor
            val (prev, prevPrev) = if (ic != null) {
                extractPreviousTokensBeforeCurrent(ic, skipChars = charsBefore)
            } else {
                null to null
            }
            wordComposer.clear()
            activeRevertRecord = null
            hasTypedInCurrentField = false
            recordWordIntoLm(raw, prev, explicitlyProtected = false, prevPrevWord = prevPrev)
            return
        }
        if (ic != null) {
            val structured = WordComposer.extractStructuredTokenBeforeCursor(ic.getTextBeforeCursor(80, 0))
            if (structured != null && DictionaryEngine.isStructuredPersonalToken(DictionaryEngine.normalizeToken(structured))) {
                hasTypedInCurrentField = false
                recordWordIntoLm(structured, null, explicitlyProtected = false)
            }
        }
    }

    private fun recordWordIntoLm(
        word: String,
        previousWord: String?,
        explicitlyProtected: Boolean,
        prevPrevWord: String? = null
    ) {
        if (!fieldPolicy.allowLearning) return
        val nowMs = System.currentTimeMillis()
        if (explicitlyProtected) {
            app.dictionaryEngine.protectWordFromAutocorrect(word, nowMs)
            app.dictionaryEngine.learnWord(word, previousWord, nowMs, explicitlyProtected = true, prevPrevWord = prevPrevWord)
            scope.launch {
                app.personalLanguageModelDb.protectWord(word, nowMs)
                app.personalLanguageModelDb.recordWord(word, previousWord, nowMs, explicitlyProtected = true, prevPrevWord = prevPrevWord)
            }
        } else {
            app.dictionaryEngine.learnWord(word, previousWord, nowMs, explicitlyProtected = false, prevPrevWord = prevPrevWord)
            scope.launch {
                app.personalLanguageModelDb.recordWord(word, previousWord, nowMs, explicitlyProtected = false, prevPrevWord = prevPrevWord)
            }
        }
    }

    private fun refreshSuggestions() {
        val settings = app.settingsRepository.settings.value
        val bar = topBar ?: return

        if (!fieldPolicy.allowPredictions || !settings.predictionsEnabled) {
            activeRevertRecord = null
            activeSpecialBarAction = null
            currentSuggestions = PredictionBarSuggestions()
            bar.setPredictions(currentSuggestions, enabled = false)
            return
        }

        val ic = currentInputConnection

        // Check Inline Quick-Math & Prefix-Triggered Text Snippets when cursor is at end of token
        if (ic != null && (wordComposer.isEmpty || wordComposer.isCursorAtEnd)) {
            val effectiveBefore = readEffectiveTextBeforeCursor(ic, maxChars = 80)
            if (settings.inlineMathEnabled) {
                val mathEval = InlineMathEvaluator.evaluateBeforeCursor(effectiveBefore)
                if (mathEval != null) {
                    activeRevertRecord = null
                    activeSpecialBarAction = SpecialBarAction.Math(mathEval)
                    val keepEqRight = if (mathEval.triggerMode == MathTriggerMode.TRAILING_EQUALS) {
                        "${mathEval.rawToken}${mathEval.formattedResult}"
                    } else {
                        ""
                    }
                    currentSuggestions = PredictionBarSuggestions(
                        left = "",
                        center = mathEval.chipLabel,
                        right = keepEqRight,
                        autoApplyCenter = false,
                        isCenterSpecialChip = true
                    )
                    bar.setPredictions(currentSuggestions, enabled = true)
                    return
                }
            }

            val snippetMatch = SnippetEngine.findMatches(effectiveBefore, app.snippets.value)
            if (snippetMatch != null) {
                activeRevertRecord = null
                activeSpecialBarAction = SpecialBarAction.Snippet(
                    matchedToken = snippetMatch.matchedToken,
                    primary = snippetMatch.primary,
                    alternatives = snippetMatch.alternatives
                )
                currentSuggestions = PredictionBarSuggestions(
                    left = snippetMatch.alternatives.getOrNull(0)?.chipPreview.orEmpty(),
                    center = snippetMatch.primary.chipPreview,
                    right = snippetMatch.alternatives.getOrNull(1)?.chipPreview.orEmpty(),
                    autoApplyCenter = false,
                    isCenterSpecialChip = true
                )
                bar.setPredictions(currentSuggestions, enabled = true)
                return
            }
        }

        activeSpecialBarAction = null

        val (prevWord, prevPrevWord) = if (ic != null) {
            extractPreviousTokensBeforeCurrent(ic, skipChars = wordComposer.charsBeforeCursor)
        } else {
            null to null
        }

        if (wordComposer.isNotEmpty) {
            val currentWord = wordComposer.word
            val revertMatch = if (!wordComposer.modifiedSinceAttach) {
                autocorrectHistory.findMatch(
                    currentWord = currentWord,
                    previousWord = prevWord,
                    wordStartOffset = wordComposer.wordStartOffset
                )
            } else {
                null
            }
            activeRevertRecord = revertMatch

            val suppressed = wordComposer.autocorrectSuppressed ||
                autocorrectHistory.isSuppressedInSession(currentWord)
            val allowAutoApply = settings.autocorrectEnabled &&
                fieldPolicy.allowAutoApplyAutocorrect &&
                wordComposer.modifiedSinceAttach &&
                wordComposer.isCursorAtEnd &&
                !suppressed

            val base = app.dictionaryEngine.suggestForComposing(
                rawInput = currentWord,
                previousWord = prevWord,
                autocorrectEnabled = allowAutoApply,
                preferStructuredTokens = fieldPolicy.preferStructuredTokens,
                prevPrevWord = prevPrevWord
            )

            currentSuggestions = if (revertMatch != null) {
                val orig = revertMatch.originalWord
                val rightCandidate = listOf(base.right, base.left, base.center)
                    .firstOrNull { cand ->
                        cand.isNotEmpty() &&
                            !cand.equals(orig, ignoreCase = true) &&
                            !cand.equals(currentWord, ignoreCase = true)
                    }
                    .orEmpty()
                base.copy(
                    left = orig,
                    center = currentWord,
                    right = rightCandidate,
                    autoApplyCenter = false,
                    isLeftRevertChip = true,
                    revertOriginalWord = orig
                )
            } else if (!allowAutoApply) {
                base.copy(autoApplyCenter = false)
            } else {
                base
            }
        } else {
            activeRevertRecord = null
            val capNext = keyboardView?.shiftState != ShiftState.OFF
            currentSuggestions = app.dictionaryEngine.suggestNextWords(
                previousWord = prevWord,
                capitalize = capNext,
                prevPrevWord = prevPrevWord
            )
        }
        bar.setPredictions(currentSuggestions, enabled = true)
    }

    private fun updateAutoCapitalization() {
        val kb = keyboardView ?: return
        if (kb.shiftState == ShiftState.CAPS_LOCK) return
        if (wordComposer.isNotEmpty) return

        val settings = app.settingsRepository.settings.value
        val info = currentInputEditorInfo
        val ic = currentInputConnection
        if (!settings.autoCapitalization || !fieldPolicy.allowAutoApplyAutocorrect || info == null || ic == null) {
            kb.shiftState = ShiftState.OFF
            return
        }

        val capsMode = ic.getCursorCapsMode(info.inputType)
        val shouldCap = if (capsMode != 0) {
            true
        } else {
            val before = ic.getTextBeforeCursor(4, 0)?.toString().orEmpty()
            before.isEmpty() ||
                before.endsWith("\n") ||
                before.endsWith(". ") ||
                before.endsWith("! ") ||
                before.endsWith("? ")
        }
        kb.shiftState = if (shouldCap) ShiftState.SHIFTED else ShiftState.OFF
    }

    // -------------------------------------------------------------------------
    // Samsung-Style Image Clipboard & `InputConnectionCompat.commitContent`
    // -------------------------------------------------------------------------

    private fun onNewImageClipAvailable(entry: ClipboardEntry, showQuickChip: Boolean) {
        if (activePanel == ActivePanel.CLIPBOARD) {
            renderClipboardPanel()
        }
        if (showQuickChip) {
            lastCapturedImageEntry = entry
            lastCapturedImageTimeMs = System.currentTimeMillis()
            maybeShowQuickClipboardChip()
        }
    }

    private fun maybeShowQuickClipboardChip(allowDuringComposing: Boolean = false) {
        val editorInfo = currentInputEditorInfo
        val fieldBlocked = activePanel != ActivePanel.KEYBOARD ||
            editorInfo?.inputType == InputType.TYPE_NULL
        if (fieldBlocked) {
            activeQuickClipKind = QuickClipKind.NONE
            topBar?.clearQuickClipboard()
            return
        }
        if (!allowDuringComposing && wordComposer.isNotEmpty && wordComposer.modifiedSinceAttach) {
            return
        }

        val now = System.currentTimeMillis()

        // 1. Fresh screenshot / copied image candidate (within 60s, non-password fields accepting image/*)
        val imgEntry = lastCapturedImageEntry
        val imgAge = now - lastCapturedImageTimeMs
        val imageFile = if (!fieldPolicy.isPasswordField &&
            imgEntry != null &&
            imgEntry.id != dismissedQuickImageId &&
            imgAge in 0..QUICK_IMAGE_CLIP_TTL_MS &&
            supportsImageMimeType(editorInfo, imgEntry.mimeType ?: "image/jpeg")
        ) {
            app.clipboardHistoryStore.resolveImageFile(imgEntry)
        } else {
            null
        }
        val imageTime = if (imageFile != null) lastCapturedImageTimeMs else Long.MIN_VALUE

        // 2. Best detected OTP / sensitive clip / regular text clip candidate from QuickClipboardState
        val textCandidate = quickClipboardState.selectBestTextCandidate(
            nowMs = now,
            isPasswordField = fieldPolicy.isPasswordField,
            isTextPasswordField = fieldPolicy.isTextPasswordField
        )
        val textTime = when (textCandidate) {
            is QuickClipboardState.QuickClipCandidate.DetectedOtp -> textCandidate.timestampMs
            is QuickClipboardState.QuickClipCandidate.SensitiveText -> textCandidate.timestampMs
            is QuickClipboardState.QuickClipCandidate.RegularText -> textCandidate.timestampMs
            QuickClipboardState.QuickClipCandidate.None -> Long.MIN_VALUE
        }

        // Show whichever eligible fresh clipboard/OTP item is most recent
        val bestTime = maxOf(imageTime, textTime)
        when {
            bestTime == Long.MIN_VALUE -> {
                activeQuickClipKind = QuickClipKind.NONE
                topBar?.clearQuickClipboard()
            }
            bestTime == imageTime && imgEntry != null && imageFile != null && imageTime > textTime -> {
                val thumb = ScreenshotClipboardObserver.decodeThumbnail(imageFile, dp(36))
                activeQuickClipKind = QuickClipKind.IMAGE
                topBar?.setQuickClipboardImage(imgEntry, thumb)
            }
            textCandidate is QuickClipboardState.QuickClipCandidate.DetectedOtp -> {
                activeQuickClipKind = QuickClipKind.OTP
                topBar?.setQuickOtp(textCandidate.code)
            }
            textCandidate is QuickClipboardState.QuickClipCandidate.SensitiveText -> {
                activeQuickClipKind = QuickClipKind.SENSITIVE_TEXT
                topBar?.setQuickClipboardText(textCandidate.text, isSensitive = true)
            }
            textCandidate is QuickClipboardState.QuickClipCandidate.RegularText -> {
                activeQuickClipKind = QuickClipKind.TEXT
                topBar?.setQuickClipboardText(textCandidate.text, isSensitive = false)
            }
            else -> {
                activeQuickClipKind = QuickClipKind.NONE
                topBar?.clearQuickClipboard()
            }
        }
    }

    private fun onLiveOtpDetected(event: DetectedOtpEvent, fromLiveArrival: Boolean) {
        if (!app.settingsRepository.settings.value.smsOtpAutoDetect) return
        val now = System.currentTimeMillis()
        val accepted = quickClipboardState.onDetectedOtp(
            code = event.code,
            sourceKey = event.sourceKey,
            timestampMs = event.timestampMs,
            nowMs = now
        )
        if (!accepted) return
        scheduleDetectedOtpExpiry(quickClipboardState.detectedOtpTimeMs, now)
        if (activePanel == ActivePanel.KEYBOARD) {
            if (fromLiveArrival && isInputViewShown) {
                inlineAutofill.onClearedByUserTyping()
                topBar?.clearInlineAutofillViews()
            }
            maybeShowQuickClipboardChip(allowDuringComposing = fromLiveArrival)
        }
    }

    private fun scheduleDetectedOtpExpiry(effectiveTimeMs: Long, nowMs: Long) {
        clearDetectedOtpRunnable?.let { mainHandler.removeCallbacks(it) }
        val remainingMs = (effectiveTimeMs + DETECTED_OTP_TTL_MS - nowMs)
            .coerceIn(1_000L, DETECTED_OTP_TTL_MS)
        val clearRunnable = Runnable {
            clearDetectedOtpRunnable = null
            val expiredCode = quickClipboardState.detectedOtpCode
            quickClipboardState.clearDetectedOtp(markDismissed = true, nowMs = System.currentTimeMillis())
            if (expiredCode != null) {
                OtpInboxBus.clearIfMatches(expiredCode)
            }
            if (activeQuickClipKind == QuickClipKind.OTP) {
                activeQuickClipKind = QuickClipKind.NONE
                topBar?.clearQuickClipboard()
                maybeShowQuickClipboardChip()
            }
        }
        clearDetectedOtpRunnable = clearRunnable
        mainHandler.postDelayed(clearRunnable, remainingMs)
    }

    private fun markQuickTextClipConsumed(pastedText: String) {
        val wasOtp = quickClipboardState.detectedOtpCode == pastedText
        val wasSensitive = quickClipboardState.transientSensitiveClipText == pastedText
        quickClipboardState.markConsumed(pastedText, nowMs = System.currentTimeMillis())
        if (wasOtp) {
            clearDetectedOtpRunnable?.let { mainHandler.removeCallbacks(it) }
            clearDetectedOtpRunnable = null
            OtpInboxBus.clearIfMatches(pastedText)
        }
        if (wasSensitive) {
            clearSensitiveClipRunnable?.let { mainHandler.removeCallbacks(it) }
            clearSensitiveClipRunnable = null
        }
        activeQuickClipKind = QuickClipKind.NONE
        topBar?.clearQuickClipboard()
    }

    private fun dismissCurrentQuickClipboard() {
        when (activeQuickClipKind) {
            QuickClipKind.IMAGE -> {
                lastCapturedImageEntry?.let { dismissedQuickImageId = it.id }
            }
            QuickClipKind.OTP -> {
                val code = quickClipboardState.detectedOtpCode
                clearDetectedOtpRunnable?.let { mainHandler.removeCallbacks(it) }
                clearDetectedOtpRunnable = null
                quickClipboardState.dismissOtp(nowMs = System.currentTimeMillis())
                if (code != null) {
                    OtpInboxBus.clearIfMatches(code)
                }
            }
            QuickClipKind.SENSITIVE_TEXT -> {
                clearSensitiveClipRunnable?.let { mainHandler.removeCallbacks(it) }
                clearSensitiveClipRunnable = null
                quickClipboardState.dismissSensitive()
            }
            QuickClipKind.TEXT -> {
                quickClipboardState.dismissRegular()
            }
            QuickClipKind.NONE -> {
                lastCapturedImageEntry?.let { dismissedQuickImageId = it.id }
                quickClipboardState.dismissRegular()
            }
        }
        activeQuickClipKind = QuickClipKind.NONE
    }

    private fun commitImageClip(entry: ClipboardEntry): Boolean {
        val ic = currentInputConnection
        val editorInfo = currentInputEditorInfo
        if (ic == null || editorInfo == null) {
            topBar?.showTransientFeedback("Text field unavailable")
            return false
        }
        val mime = entry.mimeType ?: "image/jpeg"

        if (!supportsImageMimeType(editorInfo, mime)) {
            topBar?.showTransientFeedback("This field doesn't support images")
            Toast.makeText(this, "This field doesn't support images", Toast.LENGTH_SHORT).show()
            return false
        }

        val file = app.clipboardHistoryStore.resolveImageFile(entry)
        if (file == null || !file.isFile) {
            topBar?.showTransientFeedback("Image file no longer available")
            return false
        }

        return try {
            commitComposingBeforeNonWord()
            clearTransientUndoState()
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val description = ClipDescription(entry.text.ifBlank { "Screenshot" }, arrayOf(mime))
            val contentInfo = InputContentInfoCompat(uri, description, null)
            val flags = InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION
            val committed = InputConnectionCompat.commitContent(ic, editorInfo, contentInfo, flags, null)
            if (!committed) {
                topBar?.showTransientFeedback("This field doesn't support images")
            }
            committed
        } catch (_: Exception) {
            topBar?.showTransientFeedback("Could not paste image here")
            false
        }
    }

    private fun supportsImageMimeType(editorInfo: EditorInfo?, mimeType: String): Boolean {
        if (editorInfo == null) return false
        val accepted = EditorInfoCompat.getContentMimeTypes(editorInfo)
        if (accepted.isEmpty()) return false
        for (pattern in accepted) {
            if (ClipDescription.compareMimeTypes(mimeType, pattern) ||
                pattern.equals("image/*", ignoreCase = true) ||
                pattern.equals("*/*", ignoreCase = true)
            ) {
                return true
            }
        }
        return false
    }

    // -------------------------------------------------------------------------
    // On-the-Fly Streaming Cohere Transcribe 2 Nano Dictation
    // -------------------------------------------------------------------------

    private fun handleMicButtonTap() {
        if (isVoiceFinalizing) return

        if (isVoiceRecording) {
            stopVoiceDictation()
            return
        }

        if (!hasMicPermission() || !app.transcriptionEngine.isModelAvailableOnDisk()) {
            openMainApp()
            return
        }

        startVoiceDictation()
    }

    private fun startVoiceDictation() {
        commitComposingBeforeNonWord()
        typingTracker.flushPending()
        punctuationAutoSpacer.reset()
        clearTransientUndoState()
        topBar?.clearQuickClipboard()
        inlineAutofill.onClearedByUserTyping()
        topBar?.clearInlineAutofillViews()

        if (resizeBarVisible) {
            setInlineResizeVisible(false)
        }
        if (emojiSearchActive) {
            closeEmojiSearch(returnToEmojiGrid = false)
        }
        // Keep the QWERTY keyboard visible during voice dictation!
        if (activePanel != ActivePanel.KEYBOARD) {
            switchPanel(ActivePanel.KEYBOARD)
        }

        val settings = app.settingsRepository.settings.value
        voicePreview = null
        val selectionStart = lastKnownSelStart.takeIf { it >= 0 } ?: currentInputEditorInfo?.initialSelStart
        val selectionEnd = lastKnownSelEnd.takeIf { it >= 0 } ?: currentInputEditorInfo?.initialSelEnd
        toolbarPreviewOnly = !fieldPolicy.useIcComposingSpan || selectionStart != selectionEnd
        voiceFeedback = null
        voiceHadResult = false
        voiceSegmentNeedsLeadingSpace = false
        voiceTurnCommittedText.setLength(0)
        isVoiceFinalizing = false

        val coordinator = if (settings.liveStreamingDictation) {
            StreamingDictationCoordinator<TranscriptionResult>(
                scope = scope,
                transcribeFn = { samples ->
                    app.transcriptionEngine.transcribe(
                        samples, languageOverride = settings.language, modeOverride = settings.transcriptMode
                    )
                },
                onPartial = { applyVoicePartial(it.text) },
                onCommit = { samples, result -> applyVoiceCommit(result.text, samples, result) },
                onPartialError = { topBar?.showTransientFeedback("Preview unavailable · still listening") },
                onError = { reportVoiceError(it) },
                onFinished = { finishVoiceAndReturnToQwerty() }
            ).also { it.start() }
        } else null
        streamingCoordinator = coordinator
        audioFocusManager.onDictationStart(settings.pauseMediaOnDictation)
        val started = recorder.start(
            onFrame = coordinator?.let { it::onAudioFrame },
            retainAudio = coordinator == null,
            onEnd = { reason ->
                voiceFeedback = if (reason == AudioRecorder.End.LIMIT) {
                    "Reached the 5-minute limit"
                } else {
                    audioFocusManager.onDictationEnd(endedNormally = false)
                    "Mic interrupted · check audio input"
                }
                stopVoiceDictation()
            }
        )
        if (!started) {
            coordinator?.cancel()
            streamingCoordinator = null
            audioFocusManager.onDictationEnd(endedNormally = false)
            topBar?.showTransientFeedback("Microphone busy or unavailable")
            return
        }
        isVoiceRecording = true
        topBar?.setVoiceState(isRecording = true, isFinalizing = false)
    }

    private fun reportVoiceError(error: Exception) {
        val message = if (error is IllegalStateException) error.message else null
        val feedback = message?.takeIf { it.length in 1..48 } ?: "Dictation failed · try again"
        voiceFeedback = feedback
        clearVoicePreview()
        topBar?.showTransientFeedback(feedback)
    }

    private fun stopVoiceDictation() {
        if (!isVoiceRecording) return
        isVoiceRecording = false
        isVoiceFinalizing = true
        voicePanel?.setRecordingVisual(isRecording = false, isFinalizing = true)
        topBar?.setVoiceState(isRecording = false, isFinalizing = true, statusText = "Finalizing…")

        val coordinator = streamingCoordinator
        if (coordinator != null) {
            recorder.stop()
            audioFocusManager.onDictationEnd(endedNormally = true)
            coordinator.stopAndFinish()
        } else {
            val samples = recorder.stop()
            audioFocusManager.onDictationEnd(endedNormally = true)
            batchTranscribeJob?.cancel()
            batchTranscribeJob = scope.launch {
                try {
                    val result = app.transcriptionEngine.transcribe(samples)
                    if (result.text.isNotEmpty()) {
                        executeFinalVoiceUtterance(
                            rawText = result.text,
                            appendTrailingSpace = false,
                            rawSamples = samples,
                            transcriptionResult = result
                        )
                    } else {
                        logEmptyVoiceAttemptIfSpeechPresent(samples, result)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportVoiceError(e)
                } finally {
                    if (isActive) finishVoiceAndReturnToQwerty()
                }
            }
        }
    }

    private fun cancelVoiceDictation(
        returnToKeyboard: Boolean,
        allowAudioResume: Boolean = returnToKeyboard
    ) {
        isVoiceRecording = false
        isVoiceFinalizing = false
        recorder.cancel()
        audioFocusManager.onDictationEnd(endedNormally = allowAudioResume)
        streamingCoordinator?.cancel()
        streamingCoordinator = null
        batchTranscribeJob?.cancel()
        batchTranscribeJob = null

        clearVoicePreview()

        // Revert any live-streamed segments already committed during this dictation turn
        // only when the text immediately before the cursor still matches verbatim.
        if (voiceTurnCommittedText.isNotEmpty()) {
            val committed = voiceTurnCommittedText.toString()
            currentInputConnection?.let { ic ->
                val before = ic.getTextBeforeCursor(committed.length, 0)?.toString()
                if (before == committed) {
                    markImeEdit()
                    if (ic.deleteSurroundingText(committed.length, 0)) {
                        voiceOutcomeTracker.onUserBackspace(committed.length)
                    } else {
                        topBar?.showTransientFeedback("Could not remove dictation")
                    }
                }
            }
            voiceTurnCommittedText.setLength(0)
        }

        voiceSegmentNeedsLeadingSpace = false
        clearVoiceCommandUndoState()
        voicePanel?.setRecordingVisual(isRecording = false, isFinalizing = false)
        topBar?.setVoiceState(isRecording = false, isFinalizing = false)
        if (returnToKeyboard) {
            if (activePanel != ActivePanel.KEYBOARD) {
                switchPanel(ActivePanel.KEYBOARD)
            }
            updateAutoCapitalization()
            refreshSuggestions()
        }
    }

    // Lifecycle teardown is not an explicit Cancel. Keep accepted segments and never
    // issue deletion commands against a possibly different InputConnection.
    private fun abandonVoiceTurn() {
        if (!isVoiceRecording && !isVoiceFinalizing) return
        voicePreview = null
        voiceTurnCommittedText.setLength(0)
        cancelVoiceDictation(returnToKeyboard = false, allowAudioResume = true)
    }

    private fun stopVoiceForManualTyping() {
        if (hasVoiceComposing) currentInputConnection?.finishComposingText()
        abandonVoiceTurn()
    }

    private fun clearVoicePreview(): Boolean {
        topBar?.setVoicePreview(null)
        voiceSegmentNeedsLeadingSpace = false
        if (!hasVoiceComposing) return true
        voicePreview = null
        val ic = currentInputConnection ?: return false
        markImeEdit()
        val cleared = runCatching {
            val removed = ic.setComposingText("", 1)
            ic.finishComposingText()
            removed
        }.getOrDefault(false)
        if (!cleared) topBar?.showTransientFeedback("Could not clear voice preview")
        return cleared
    }

    private fun applyVoicePartial(text: String) {
        if (!isVoiceRecording || isVoiceFinalizing || text.isEmpty() || fieldPolicy.isPasswordField) return
        val ic = currentInputConnection ?: return
        val biased = app.postProcessTranscript(text)
        if (biased.isEmpty()) return
        if (!toolbarPreviewOnly) {
            if (!hasVoiceComposing) voiceSegmentNeedsLeadingSpace = checkNeedsLeadingSpace(ic)
            val formatted = if (voiceSegmentNeedsLeadingSpace) " $biased" else biased
            if (formatted == voicePreview) return
            markImeEdit()
            if (ic.setComposingText(formatted, 1)) {
                voicePreview = formatted
                return
            }
            toolbarPreviewOnly = true
        }
        topBar?.setVoicePreview(biased)
    }

    private fun applyVoiceCommit(
        text: String,
        rawSamples: FloatArray? = null,
        transcriptionResult: TranscriptionResult? = null
    ) {
        if (text.isEmpty()) {
            clearVoicePreview()
            if (rawSamples != null) {
                logEmptyVoiceAttemptIfSpeechPresent(rawSamples, transcriptionResult)
            }
            return
        }
        executeFinalVoiceUtterance(
            rawText = text,
            appendTrailingSpace = !isVoiceFinalizing,
            rawSamples = rawSamples,
            transcriptionResult = transcriptionResult
        )
    }

    private fun executeFinalVoiceUtterance(
        rawText: String,
        appendTrailingSpace: Boolean,
        rawSamples: FloatArray? = null,
        transcriptionResult: TranscriptionResult? = null
    ) {
        val ic = checkNotNull(currentInputConnection) { "Text field unavailable" }
        val settings = app.settingsRepository.settings.value
        val buffer = createVoiceTextBuffer(ic)
        val shouldLogVoice = isTrainingLoggingActive()
        val vocabReplacedText = app.postProcessTranscript(rawText)

        var editorBeforePreInsert = ""
        var editorAfterPreInsert = ""
        var finalInsertedText = ""

        ic.beginBatchEdit()
        val outcome = try {
            check(clearVoicePreview()) { "Could not replace voice preview" }

            if (shouldLogVoice) {
                editorBeforePreInsert = ic.getTextBeforeCursor(VOICE_OUTCOME_CONTEXT_BEFORE, 0)?.toString().orEmpty()
                editorAfterPreInsert = ic.getTextAfterCursor(VOICE_OUTCOME_CONTEXT_AFTER, 0)?.toString().orEmpty()
            }

            val prevHistorySize = dictatedUtteranceHistory.size
            val prevLast = dictatedUtteranceHistory.lastOrNull()
            val res = VoiceCommandProcessor.execute(
                buffer = buffer,
                utteranceHistory = dictatedUtteranceHistory,
                rawUtterance = rawText,
                commandsEnabled = settings.voiceCommandsEnabled,
                vocabTransform = { segment -> app.postProcessTranscript(segment) },
                appendTrailingSpace = appendTrailingSpace
            )
            if (!res.commandFired) {
                val newlyCommitted = if (dictatedUtteranceHistory.size > prevHistorySize ||
                    dictatedUtteranceHistory.lastOrNull() != prevLast
                ) {
                    dictatedUtteranceHistory.lastOrNull().orEmpty()
                } else {
                    ""
                }
                finalInsertedText = newlyCommitted
                if (newlyCommitted.isNotEmpty()) {
                    voiceTurnCommittedText.append(newlyCommitted)
                }
            } else {
                finalInsertedText = res.undoSnapshot?.insertedText.orEmpty()
                // After a command edit, don't let Cancel try to verbatim-revert across deleted spans
                voiceTurnCommittedText.setLength(0)
            }
            voiceHadResult = true
            res
        } finally {
            ic.endBatchEdit()
        }

        if (shouldLogVoice) {
            val nowMs = System.currentTimeMillis()
            val utteranceId = app.trainingLogRepository.nextUtteranceId(nowMs)
            val parsedCmds = VoiceCommandProcessor.parse(rawText, enabled = settings.voiceCommandsEnabled)
            val isPureScratchThat = outcome.commandFired &&
                parsedCmds.triggeredCommands.contains(VoiceCommandType.SCRATCH_THAT) &&
                finalInsertedText.isBlank()

            val clipSamples = if (rawSamples != null && rawSamples.isNotEmpty()) {
                val trimmed = WavAudioWriter.trimWithPadding(rawSamples)
                if (trimmed.isNotEmpty()) trimmed else rawSamples
            } else {
                null
            }
            val audioStats = if (clipSamples != null) {
                WavAudioWriter.computeStats(clipSamples)
            } else {
                WavAudioWriter.computeStats(FloatArray(0))
            }
            val durationMs = if (audioStats.durationMs > 0L) {
                audioStats.durationMs
            } else {
                transcriptionResult?.audioDurationMs ?: 0L
            }
            val lowConfLogs = transcriptionResult?.lowConfTokens?.map {
                LowConfTokenLog(text = it.text, prob = it.prob)
            }.orEmpty()

            app.trainingLogRepository.logVoiceEvent(
                event = VoiceLogEvent(
                    utteranceId = utteranceId,
                    tsMs = nowMs,
                    audioFile = if (clipSamples != null && clipSamples.isNotEmpty()) "audio/$utteranceId.wav" else "",
                    durationMs = durationMs,
                    sampleRate = WavAudioWriter.DEFAULT_SAMPLE_RATE,
                    rmsDb = audioStats.rmsDb,
                    peakAmp = audioStats.peakAmp,
                    appPkg = currentInputEditorInfo?.packageName.orEmpty(),
                    modelId = ModelSpec.MODEL_DIR_NAME,
                    language = settings.language.code,
                    transcriptMode = settings.transcriptMode.key,
                    rawAsrText = rawText,
                    vocabReplacedText = vocabReplacedText,
                    finalInsertedText = finalInsertedText,
                    voiceCommandApplied = outcome.commandFired,
                    avgTokenProb = transcriptionResult?.avgTokenProb ?: 1f,
                    minTokenProb = transcriptionResult?.minTokenProb ?: 1f,
                    lowConfTokens = lowConfLogs
                ),
                pcmSamples = clipSamples
            )

            if (isPureScratchThat) {
                // Keep the previous dictated utterance active and flagged so the immediately following
                // re-dictation links retry_utterance_id to it!
                voiceOutcomeTracker.onScratchThatDeletedPrevious()
            } else {
                voiceOutcomeTracker.onUtteranceInserted(
                    utteranceId = utteranceId,
                    rawAsrText = rawText,
                    finalInsertedText = finalInsertedText,
                    contextBefore = editorBeforePreInsert,
                    contextAfter = editorAfterPreInsert,
                    hadVoiceCommand = outcome.commandFired,
                    editorBeforeForPrev = editorBeforePreInsert,
                    editorAfterForPrev = editorAfterPreInsert,
                    nowMs = nowMs
                )
            }
        }

        if (outcome.commandFired && outcome.undoSnapshot != null) {
            haptics.tap(topBar)
            activeVoiceCommandUndo = outcome.undoSnapshot
            topBar?.showVoiceCommandUndo(outcome.commandSummary)
        }
    }

    private fun logEmptyVoiceAttemptIfSpeechPresent(
        rawSamples: FloatArray,
        transcriptionResult: TranscriptionResult?
    ) {
        if (!isTrainingLoggingActive() || rawSamples.isEmpty()) return
        val trimmed = WavAudioWriter.trimWithPadding(rawSamples)
        val effectiveSamples = if (trimmed.isNotEmpty()) trimmed else rawSamples
        val stats = WavAudioWriter.computeStats(effectiveSamples)
        if (!WavAudioWriter.hasProbableSpeech(stats)) return

        val settings = app.settingsRepository.settings.value
        val nowMs = System.currentTimeMillis()
        val utteranceId = app.trainingLogRepository.nextUtteranceId(nowMs)
        app.trainingLogRepository.logVoiceEvent(
            event = VoiceLogEvent(
                utteranceId = utteranceId,
                tsMs = nowMs,
                audioFile = "audio/$utteranceId.wav",
                durationMs = stats.durationMs,
                sampleRate = WavAudioWriter.DEFAULT_SAMPLE_RATE,
                rmsDb = stats.rmsDb,
                peakAmp = stats.peakAmp,
                appPkg = currentInputEditorInfo?.packageName.orEmpty(),
                modelId = ModelSpec.MODEL_DIR_NAME,
                language = settings.language.code,
                transcriptMode = settings.transcriptMode.key,
                rawAsrText = "",
                vocabReplacedText = "",
                finalInsertedText = "",
                voiceCommandApplied = false,
                avgTokenProb = transcriptionResult?.avgTokenProb ?: 0f,
                minTokenProb = transcriptionResult?.minTokenProb ?: 0f,
                lowConfTokens = emptyList()
            ),
            pcmSamples = effectiveSamples
        )
        voiceOutcomeTracker.emitEmptyOrNoSpeech(
            utteranceId = utteranceId,
            speechDetectedByRms = true,
            nowMs = nowMs
        )
    }

    private fun handleUndoVoiceCommand() {
        val snapshot = activeVoiceCommandUndo ?: return
        activeVoiceCommandUndo = null
        topBar?.clearVoiceCommandUndo()
        val ic = currentInputConnection ?: return
        val buffer = createVoiceTextBuffer(ic)
        ic.beginBatchEdit()
        try {
            if (hasVoiceComposing) {
                markImeEdit()
                ic.finishComposingText()
                voicePreview = null
            }
            check(VoiceCommandProcessor.undo(buffer, dictatedUtteranceHistory, snapshot))
        } catch (e: IllegalStateException) {
            topBar?.showTransientFeedback("Could not undo here")
            return
        } finally {
            ic.endBatchEdit()
        }
        voiceOutcomeTracker.onVoiceCommandUndone(snapshot.literalCommitText)
        punctuationAutoSpacer.reset()
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun clearVoiceCommandUndoState() {
        activeVoiceCommandUndo = null
        topBar?.clearVoiceCommandUndo()
    }

    private fun createVoiceTextBuffer(ic: InputConnection): VoiceTextBuffer = object : VoiceTextBuffer {
        override fun textBeforeCursor(maxChars: Int): String =
            ic.getTextBeforeCursor(maxChars.coerceAtLeast(1), 0)?.toString().orEmpty()

        override fun commitText(text: String) {
            if (text.isEmpty()) return
            markImeEdit()
            check(ic.commitText(text, 1)) { "Could not insert dictation here" }
        }

        override fun deleteBeforeCursor(charCount: Int) {
            if (charCount <= 0) return
            markImeEdit()
            check(ic.deleteSurroundingText(charCount, 0)) { "Could not edit this field" }
        }
    }

    private fun finishVoiceAndReturnToQwerty() {
        isVoiceRecording = false
        isVoiceFinalizing = false
        streamingCoordinator = null
        audioFocusManager.onDictationEnd(endedNormally = true)
        clearVoicePreview()
        voiceTurnCommittedText.setLength(0)
        voicePanel?.setRecordingVisual(isRecording = false, isFinalizing = false)
        topBar?.setVoiceState(isRecording = false, isFinalizing = false)
        if (activePanel != ActivePanel.KEYBOARD) {
            switchPanel(ActivePanel.KEYBOARD)
        }
        updateAutoCapitalization()
        refreshSuggestions()
        val feedback = voiceFeedback ?: if (!voiceHadResult) "No speech detected · try again" else null
        feedback?.let { topBar?.showTransientFeedback(it) }
    }

    private fun checkNeedsLeadingSpace(ic: InputConnection): Boolean {
        val before = ic.getTextBeforeCursor(1, 0)
        return !before.isNullOrEmpty() &&
            !before[0].isWhitespace() &&
            before[0] !in charArrayOf('(', '[', '{', '"', '\'', '\n')
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun markImeEdit() {
        ignoreSelectionUpdatesUntilMs = SystemClock.uptimeMillis() + 200L
    }

    private fun absDelta(a: Int, b: Int): Int = if (a >= b) a - b else b - a

    private fun pasteText(text: String): Boolean {
        stopVoiceForManualTyping()
        commitComposingBeforeNonWord()
        markImeEdit()
        val inserted = runCatching { currentInputConnection?.commitText(text, 1) }.getOrNull()
        if (inserted != true) {
            topBar?.showTransientFeedback("Could not paste here")
            return false
        }
        typingTracker.flushPending()
        voiceOutcomeTracker.onUserTyped(text.length)
        punctuationAutoSpacer.reset()
        clearTransientUndoState()
        updateAutoCapitalization()
        refreshSuggestions()
        return true
    }

    private fun scheduleClipboardCaptureRetry(showQuickChip: Boolean, attempt: Int = 0) {
        cancelClipboardCaptureRetry()
        val delayMs = QuickClipboardState.nextRetryDelayMs(attempt) ?: return
        val runnable = Runnable {
            pendingClipRetryRunnable = null
            if (!isInputViewShown && activePanel != ActivePanel.CLIPBOARD) return@Runnable
            val shouldShow = showQuickChip && activePanel == ActivePanel.KEYBOARD
            val captured = captureCurrentPrimaryClip(showQuickChip = shouldShow)
            if (!captured && (quickClipboardState.pendingClipChangeWhileHidden || activePanel == ActivePanel.CLIPBOARD || isInputViewShown)) {
                scheduleClipboardCaptureRetry(showQuickChip = shouldShow, attempt = attempt + 1)
            } else if (captured && activePanel == ActivePanel.CLIPBOARD) {
                renderClipboardPanel()
            }
        }
        pendingClipRetryRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelClipboardCaptureRetry() {
        pendingClipRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingClipRetryRunnable = null
    }

    private fun scheduleSensitiveClipExpiry(effectiveTimeMs: Long, nowMs: Long) {
        clearSensitiveClipRunnable?.let { mainHandler.removeCallbacks(it) }
        val remainingMs = (effectiveTimeMs + SENSITIVE_CLIP_TTL_MS - nowMs)
            .coerceIn(1_000L, SENSITIVE_CLIP_TTL_MS)
        val clearRunnable = Runnable {
            clearTransientSensitiveClip(clearBar = true, markExpired = true)
        }
        clearSensitiveClipRunnable = clearRunnable
        mainHandler.postDelayed(clearRunnable, remainingMs)
    }

    private fun clearTransientSensitiveClip(clearBar: Boolean, markExpired: Boolean = false) {
        clearSensitiveClipRunnable?.let { mainHandler.removeCallbacks(it) }
        clearSensitiveClipRunnable = null
        quickClipboardState.clearSensitive(markExpired = markExpired)
        if (clearBar && (activeQuickClipKind == QuickClipKind.SENSITIVE_TEXT || topBar?.isShowingSensitiveQuickClipboard == true)) {
            activeQuickClipKind = QuickClipKind.NONE
            topBar?.clearQuickClipboard()
            maybeShowQuickClipboardChip()
        }
    }

    private fun isClipSensitive(description: ClipDescription?): Boolean {
        val extras = description?.extras ?: return false
        val key = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ClipDescription.EXTRA_IS_SENSITIVE
        } else {
            EXTRA_IS_SENSITIVE_COMPAT
        }
        return extras.getBoolean(key, false)
    }

    private fun extractClipText(clip: ClipData): String {
        val parts = ArrayList<String>(clip.itemCount)
        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i) ?: continue
            val extracted = extractClipItemText(item)
            if (extracted.isNotEmpty()) {
                parts.add(extracted)
            }
        }
        return parts.joinToString("\n").trim()
    }

    private fun extractClipItemText(item: ClipData.Item): String {
        // 1. Direct text (covers ClipData.newPlainText and custom MIME types with plain CharSequence)
        val direct = item.text?.toString()?.trim().orEmpty()
        if (direct.isNotEmpty()) return direct

        // 2. HTML text fallback (in-app Copy buttons that pass empty/null plainText alongside htmlText)
        val html = item.htmlText
        if (!html.isNullOrBlank()) {
            val parsedHtml = runCatching {
                Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString().trim()
            }.getOrNull().orEmpty()
            if (parsedHtml.isNotEmpty()) return parsedHtml
            val stripped = ClipboardHistoryStore.stripHtmlTags(html)
            if (stripped.isNotEmpty()) return stripped
        }

        // 3. Standard coerceToText fallback (handles text/* content URIs & intents)
        val coerced = runCatching {
            item.coerceToText(this)?.toString()?.trim()
        }.getOrNull().orEmpty()
        if (coerced.isNotEmpty()) return coerced

        // 4. Web / mailto / tel URI fallback if coerceToText failed or returned empty
        val uri = item.uri
        if (uri != null) {
            val scheme = uri.scheme?.lowercase()
            if (scheme == "http" || scheme == "https" || scheme == "mailto" || scheme == "tel") {
                return uri.toString().trim()
            }
        }
        return ""
    }

    /**
     * Reads the current system primary clip when accessible to the IME window.
     *
     * Returns `true` if `ClipboardManager.primaryClip` was readable (even if already captured or empty),
     * or `false` if `primaryClip` returned `null`/empty (e.g. Android 10–16 blocked background/pre-focus read),
     * signalling callers to retain [pendingClipChangeWhileHidden] and retry on [onWindowShown].
     */
    private fun captureCurrentPrimaryClip(
        showQuickChip: Boolean,
        fromListener: Boolean = false
    ): Boolean {
        val cm = clipboardManager ?: return false
        return try {
            val clip = cm.primaryClip ?: return false
            if (clip.itemCount <= 0) return false

            val now = System.currentTimeMillis()
            val desc = clip.description
            val clipTimestampMs = desc?.timestamp ?: 0L
            val isSensitive = isClipSensitive(desc)

            // Check if any item is a copied image URI (skip for sensitive clips)
            if (!isSensitive && desc != null) {
                for (i in 0 until clip.itemCount) {
                    val uri = clip.getItemAt(i)?.uri ?: continue
                    var imageMime: String? = null
                    for (m in 0 until desc.mimeTypeCount) {
                        val mt = desc.getMimeType(m)
                        if (mt.startsWith("image/", ignoreCase = true)) {
                            imageMime = mt
                            break
                        }
                    }
                    if (imageMime == null) {
                        val resolved = runCatching { contentResolver.getType(uri) }.getOrNull()
                        if (resolved != null && resolved.startsWith("image/", ignoreCase = true)) {
                            imageMime = resolved
                        }
                    }
                    if (imageMime != null) {
                        quickClipboardState.pendingClipChangeWhileHidden = false
                        val isFresh = ClipboardHistoryStore.isClipFresh(
                            clipTimestampMs = clipTimestampMs,
                            nowMs = now,
                            maxAgeMs = QUICK_IMAGE_CLIP_TTL_MS,
                            observedLiveChange = fromListener
                        )
                        screenshotObserver?.captureImageFromUriAsync(
                            uri = uri,
                            mimeType = imageMime,
                            label = "Copied image",
                            clipTimestampMs = clipTimestampMs,
                            showQuickChip = showQuickChip && isFresh
                        )
                        return true
                    }
                }
            }

            val text = extractClipText(clip)
            if (text.isEmpty()) {
                quickClipboardState.pendingClipChangeWhileHidden = false
                return true
            }

            val alreadyInStore = if (!isSensitive) {
                if (clipTimestampMs > 0L) {
                    app.clipboardHistoryStore.hasTextClip(text, minTimestampMs = clipTimestampMs)
                } else {
                    app.clipboardHistoryStore.hasTextClip(text)
                }
            } else {
                false
            }

            val outcome = quickClipboardState.onTextClipObserved(
                text = text,
                clipTimestampMs = clipTimestampMs,
                isSensitive = isSensitive,
                alreadyInStore = alreadyInStore,
                showQuickChip = showQuickChip,
                fromListener = fromListener,
                nowMs = now
            )

            if (isSensitive && quickClipboardState.transientSensitiveClipText != null) {
                scheduleSensitiveClipExpiry(quickClipboardState.transientSensitiveClipTimeMs, now)
            } else if (!isSensitive) {
                clearSensitiveClipRunnable?.let { mainHandler.removeCallbacks(it) }
                clearSensitiveClipRunnable = null
            }

            if (outcome.shouldPersistToHistory) {
                app.clipboardHistoryStore.addClip(text, nowMs = outcome.persistTimestampMs)
            }

            if (outcome.clearStaleInlineAutofill && showQuickChip) {
                inlineAutofill.onClearedByUserTyping()
                topBar?.clearInlineAutofillViews()
            }

            if (outcome.shouldEvaluateQuickChip) {
                maybeShowQuickClipboardChip(allowDuringComposing = outcome.allowDuringComposing)
            }
            if (activePanel == ActivePanel.CLIPBOARD) {
                renderClipboardPanel()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun sendNavKeyEvent(keyCode: Int, shiftHeld: Boolean) {
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        val meta = if (shiftHeld) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, meta))
    }

    private fun extractPreviousTokensBeforeCurrent(ic: InputConnection, skipChars: Int): Pair<String?, String?> {
        val raw = ic.getTextBeforeCursor(skipChars + 64, 0) ?: return null to null
        return WordComposer.extractPreviousTokensBeforeCurrent(raw, skipChars = skipChars)
    }

    private fun applyShiftToWord(word: String, shift: ShiftState): String {
        val normalized = DictionaryEngine.applyCasing("", word)
        return when (shift) {
            ShiftState.CAPS_LOCK -> normalized.uppercase()
            ShiftState.SHIFTED -> normalized.replaceFirstChar { it.uppercaseChar() }
            ShiftState.OFF -> normalized
        }
    }

    private fun updateFieldFlags(info: EditorInfo?) {
        fieldPolicy = FieldInputPolicy.fromEditorInfo(info)
        isSensitiveFieldForTraining = SensitiveFieldGuard.isSensitive(info)
        if (::typingTracker.isInitialized) {
            typingTracker.setLoggingAllowed(isTrainingLoggingActive())
        }
    }

    private fun isTrainingLoggingActive(): Boolean =
        !isSensitiveFieldForTraining && app.settingsRepository.settings.value.trainingLoggingEnabled

    private fun currentOrientationLabel(): String =
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            "landscape"
        } else {
            "portrait"
        }

    private fun refreshTypingKeyboardMetrics() {
        val kb = keyboardView ?: return
        typingTracker.updateKeyboardMetrics(
            orientation = currentOrientationLabel(),
            kbW = kb.width,
            kbH = kb.height
        )
    }

    private fun buildPrevWordsList(prevWord: String?, prevPrevWord: String?): List<String> {
        val out = ArrayList<String>(2)
        if (!prevPrevWord.isNullOrBlank()) out.add(prevPrevWord.trim())
        if (!prevWord.isNullOrBlank()) out.add(prevWord.trim())
        return out
    }

    private fun readEditorContextForVoiceOutcome(): Pair<String, String> {
        val ic = currentInputConnection ?: return "" to ""
        val before = runCatching {
            ic.getTextBeforeCursor(VOICE_OUTCOME_CONTEXT_BEFORE, 0)?.toString().orEmpty()
        }.getOrDefault("")
        val after = runCatching {
            ic.getTextAfterCursor(VOICE_OUTCOME_CONTEXT_AFTER, 0)?.toString().orEmpty()
        }.getOrDefault("")
        return before to after
    }

    /** Learning is skipped on password / incognito fields and when calibration is switched off. */
    private fun isTouchLearningActive(): Boolean =
        app.touchCalibrator.enabled && fieldPolicy.allowLearning

    private fun commitCalibrationWord(rawTyped: String, committed: String) {
        if (isTouchLearningActive()) {
            calibrationTaps.onWordCommitted(rawTyped, committed)
        } else {
            calibrationTaps.clear()
        }
    }

    private fun finishTouchCalibrationForField() {
        if (isTouchLearningActive()) {
            calibrationTaps.flushPendingAutocorrect()
        } else {
            calibrationTaps.onAutocorrectReverted()
        }
        calibrationTaps.clear()
        app.saveTouchCalibration()
    }

    /**
     * Feeds the voice outcome tracker the editor text after every selection change while a
     * dictated utterance is pending, so an app-side Send that clears the field is detected
     * immediately instead of being scored as a delete.
     */
    private fun observeEditorForVoiceOutcome(newSelStart: Int, newSelEnd: Int) {
        if (!::voiceOutcomeTracker.isInitialized || voiceOutcomeTracker.activeUtteranceId == null) return
        if (isVoiceRecording || isVoiceFinalizing || hasVoiceComposing) return
        val (before, after) = readEditorContextForVoiceOutcome()
        // An empty read only counts as a cleared field when the cursor really sits at 0.
        if (before.isEmpty() && after.isEmpty() && (newSelStart != 0 || newSelEnd != 0)) return
        voiceOutcomeTracker.onEditorSnapshot(before, after)
    }

    private fun finalizeActiveVoiceOutcome(reason: VoiceOutcomeFinalizeReason) {
        if (!::voiceOutcomeTracker.isInitialized || voiceOutcomeTracker.activeUtteranceId == null) return
        val (before, after) = readEditorContextForVoiceOutcome()
        voiceOutcomeTracker.finalizeActive(
            currentEditorBefore = before,
            currentEditorAfter = after,
            reason = reason
        )
    }

    private fun tryAttachWordAtCursor(
        ic: InputConnection,
        cursorPos: Int,
        includeTrailingApostrophe: Boolean = false
    ): Boolean {
        if (!fieldPolicy.useIcComposingSpan) return false
        val before = ic.getTextBeforeCursor(MAX_WORD_SCAN_CHARS, 0)
        val after = ic.getTextAfterCursor(MAX_WORD_SCAN_CHARS, 0)
        val boundary = WordComposer.findWordAtCursor(
            textBeforeCursor = before,
            textAfterCursor = after,
            cursorPos = cursorPos,
            includeTrailingApostrophe = includeTrailingApostrophe
        ) ?: return false

        var attached = false
        if (boundary.wordStartOffset >= 0 && boundary.wordEndOffset > boundary.wordStartOffset) {
            markImeEdit()
            attached = try {
                ic.setComposingRegion(boundary.wordStartOffset, boundary.wordEndOffset)
            } catch (_: Exception) {
                false
            }
        }
        wordComposer.attachExisting(boundary, attachedToIc = attached)
        return true
    }

    private fun readEffectiveTextBeforeCursor(ic: InputConnection, maxChars: Int): String {
        val rawBefore = ic.getTextBeforeCursor(maxChars, 0)?.toString().orEmpty()
        val beforeWordPart = if (wordComposer.isNotEmpty) {
            wordComposer.word.substring(0, wordComposer.charsBeforeCursor)
        } else {
            ""
        }
        return if (beforeWordPart.isNotEmpty() && !rawBefore.endsWith(beforeWordPart)) {
            rawBefore + beforeWordPart
        } else {
            rawBefore
        }
    }

    private fun replaceTrailingTokenInEditor(
        ic: InputConnection,
        tokenToReplace: String,
        replacement: String
    ) {
        val wasAttached = wordComposer.attachedToIc
        wordComposer.clear()
        activeRevertRecord = null
        activeSpecialBarAction = null
        clearTransientUndoState()
        punctuationAutoSpacer.reset()

        markImeEdit()
        ic.beginBatchEdit()
        try {
            if (wasAttached) {
                ic.finishComposingText()
            }
            val before = ic.getTextBeforeCursor(tokenToReplace.length + 2, 0)?.toString().orEmpty()
            if (before.endsWith(tokenToReplace, ignoreCase = true)) {
                ic.deleteSurroundingText(tokenToReplace.length, 0)
            }
            ic.commitText(replacement, 1)
        } finally {
            ic.endBatchEdit()
        }

        if (keyboardView?.shiftState == ShiftState.SHIFTED) {
            keyboardView?.shiftState = ShiftState.OFF
        }
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun appendAfterTrailingTokenInEditor(ic: InputConnection, textToAppend: String) {
        val wasAttached = wordComposer.attachedToIc
        wordComposer.clear()
        activeRevertRecord = null
        activeSpecialBarAction = null
        clearTransientUndoState()
        punctuationAutoSpacer.reset()

        markImeEdit()
        ic.beginBatchEdit()
        try {
            if (wasAttached) {
                ic.finishComposingText()
            }
            ic.commitText(textToAppend, 1)
        } finally {
            ic.endBatchEdit()
        }

        if (keyboardView?.shiftState == ShiftState.SHIFTED) {
            keyboardView?.shiftState = ShiftState.OFF
        }
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun resetComposingAndUndoState() {
        wordComposer.clear()
        activeRevertRecord = null
        activeSpecialBarAction = null
        clearTransientUndoState()
        punctuationAutoSpacer.reset()
    }

    private fun clearTransientUndoState() {
        lastAutocorrect = null
        lastSwipe = null
        clearVoiceCommandUndoState()
    }

    private fun openMainApp(openSheet: String? = null) {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (!openSheet.isNullOrBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_SHEET, openSheet)
            }
        }
        startActivity(intent)
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        private const val DOUBLE_SPACE_PERIOD_MS = 420L
        private const val MAX_WORD_SCAN_CHARS = 64
        private const val QUICK_TEXT_CLIP_TTL_MS = 120_000L
        private const val QUICK_IMAGE_CLIP_TTL_MS = 60_000L
        private const val SENSITIVE_CLIP_TTL_MS = 60_000L
        private const val DETECTED_OTP_TTL_MS = QuickClipboardState.DEFAULT_OTP_TTL_MS
        private const val INLINE_SPEC_COUNT = 10
        private const val EXTRA_IS_SENSITIVE_COMPAT = "android.content.extra.IS_SENSITIVE"
        private const val VOICE_OUTCOME_CONTEXT_BEFORE = 512
        private const val VOICE_OUTCOME_CONTEXT_AFTER = 256
    }
}
