package com.nanovoice.app.ime

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import com.nanovoice.app.audio.AudioRecorder
import com.nanovoice.app.audio.StreamingDictationCoordinator
import com.nanovoice.app.audio.StreamingVoiceSegmenter
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.data.KeyboardAlignment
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
import com.nanovoice.app.keyboard.clipboard.ScreenshotClipboardObserver
import com.nanovoice.app.keyboard.dict.DictionaryEngine
import com.nanovoice.app.keyboard.dict.PredictionBarSuggestions
import com.nanovoice.app.keyboard.swipe.SwipePoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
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
        SENSITIVE_TEXT,
        TEXT
    }

    private val app: NanoVoiceApp get() = application as NanoVoiceApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recorder = AudioRecorder()
    private lateinit var haptics: HapticFeedbackHelper

    private var settingsJob: Job? = null
    private var dictReadyJob: Job? = null
    private var voiceObserverJob: Job? = null
    private var batchTranscribeJob: Job? = null
    private var streamingCoordinator: StreamingDictationCoordinator? = null
    private var screenshotObserver: ScreenshotClipboardObserver? = null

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
    private var activeRevertRecord: AutocorrectRecord? = null
    private var currentSuggestions = PredictionBarSuggestions()
    private var lastAutocorrect: LastAutocorrect? = null
    private var lastSwipe: LastSwipe? = null
    private val punctuationAutoSpacer = PunctuationAutoSpacer()
    private var lastSpaceTapMs = 0L
    private var lastKnownSelStart = -1
    private var lastKnownSelEnd = -1
    // Prevents async Compose/WebView onUpdateSelection callbacks from wiping active composing mid-word!
    private var ignoreSelectionUpdatesUntilMs = 0L

    // Granular field sensitivity flags
    private var isPasswordField = false
    private var isNoLearningField = false
    private var isNoAutocorrectField = false
    private var isAutoSpaceEligibleField = true

    // Voice dictation state
    private var isVoiceRecording = false
    private var isVoiceFinalizing = false
    private var hasVoiceComposing = false
    private var voiceSegmentNeedsLeadingSpace = false
    private val voiceTurnCommittedText = StringBuilder()

    // Android Inline Autofill state
    private var inlineRequestGeneration = 0
    private var pendingInlineSuggestionsResponse: InlineSuggestionsResponse? = null

    // System clipboard & screenshot quick-chip state
    private var clipboardManager: ClipboardManager? = null
    private var pendingClipChangeWhileHidden = false
    private var hasCompletedInitialClipSync = false
    private var lastCapturedClipText: String? = null
    private var lastCapturedClipTimeMs = 0L
    private var lastCapturedClipSignature: String? = null
    private var dismissedQuickClipSignature: String? = null
    private var transientSensitiveClipText: String? = null
    private var transientSensitiveClipTimeMs = 0L
    private var transientSensitiveClipSignature: String? = null
    private var lastCapturedImageEntry: ClipboardEntry? = null
    private var lastCapturedImageTimeMs = 0L
    private var dismissedQuickImageId: String? = null
    private var activeQuickClipKind = QuickClipKind.NONE
    private var pendingClipRetryRunnable: Runnable? = null
    private var clearSensitiveClipRunnable: Runnable? = null

    private val primaryClipListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!isInputViewShown) {
            pendingClipChangeWhileHidden = true
        }
        val captured = captureCurrentPrimaryClip(showQuickChip = true, fromListener = true)
        if (!captured) {
            pendingClipChangeWhileHidden = true
            if (isInputViewShown) {
                scheduleClipboardCaptureRetry(showQuickChip = true)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        haptics = HapticFeedbackHelper(this)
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
            onNewImageCaptured = { entry ->
                onNewImageClipAvailable(entry, showQuickChip = true)
            }
        )
        if (app.settingsRepository.settings.value.screenshotToClipboard) {
            screenshotObserver?.startObserving()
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
                    markQuickTextClipConsumed(text)
                    pasteText(text)
                }

                override fun onQuickClipboardPasteImage(entry: ClipboardEntry) {
                    haptics.tap(this@apply)
                    dismissedQuickImageId = entry.id
                    activeQuickClipKind = QuickClipKind.NONE
                    commitImageClip(entry)
                }

                override fun onDismissQuickClipboard() {
                    dismissCurrentQuickClipboard()
                }

                override fun onDismissInlineAutofill() {
                    haptics.tap(this@apply)
                    refreshSuggestions()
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
            listener = object : SwiftKeyKeyboardView.Listener {
                override fun onTextKey(text: String) = handleTextKey(text)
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
                override fun onSwipeCompleted(normalizedPath: List<SwipePoint>) =
                    handleSwipeCompleted(normalizedPath, appendTrailingSpace = false)
                override fun onSwipeWordBoundary(normalizedPath: List<SwipePoint>) =
                    handleSwipeCompleted(normalizedPath, appendTrailingSpace = true)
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
                    pasteText(text)
                    switchPanel(ActivePanel.KEYBOARD)
                }

                override fun onPasteImageClip(entry: ClipboardEntry) {
                    haptics.tap(this@apply)
                    dismissedQuickImageId = entry.id
                    if (commitImageClip(entry)) {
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
                    currentInputConnection?.performContextMenuAction(android.R.id.copy)
                    topBar?.showTransientFeedback("Copied")
                }

                override fun onCut() {
                    haptics.tap(this@apply)
                    currentInputConnection?.performContextMenuAction(android.R.id.cut)
                    topBar?.showTransientFeedback("Cut")
                }

                override fun onPaste() {
                    haptics.tap(this@apply)
                    commitComposingBeforeNonWord()
                    currentInputConnection?.performContextMenuAction(android.R.id.paste)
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

        val rootFrame = ImeRootContainer(this, mainColumn, overlay).apply {
            setBackgroundColor(KeyboardTheme.BG)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        rootContainer = rootFrame

        applySettings(app.settingsRepository.settings.value)
        bindObservers()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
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
        private val overlayChild: View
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
        if (!restarting) {
            clearInlineAutofillState()
            autocorrectHistory.clear()
            lastKnownSelStart = -1
            lastKnownSelEnd = -1
        }
        resetComposingAndUndoState()
        updateFieldFlags(attribute)
        keyboardView?.enterAction = EnterAction.fromEditorInfo(attribute)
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
        keyboardView?.resetPageToQwerty()
        setInlineResizeVisible(false)
        closeEmojiSearch(returnToEmojiGrid = false)
        switchPanel(ActivePanel.KEYBOARD)

        captureCurrentPrimaryClip(showQuickChip = false)
        if (settings.screenshotToClipboard) {
            screenshotObserver?.startObserving()
            screenshotObserver?.scanRecentScreenshotsAsync(maxAgeMs = 120_000L)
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
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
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
        clearInlineAutofillState()
        if (isVoiceRecording || isVoiceFinalizing) {
            cancelVoiceDictation(returnToKeyboard = true)
        }
        if (finishingInput) {
            autocorrectHistory.clear()
            lastKnownSelStart = -1
            lastKnownSelEnd = -1
        }
        closeEmojiSearch(returnToEmojiGrid = false)
        resetComposingAndUndoState()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        clearInlineAutofillState()
        autocorrectHistory.clear()
        lastKnownSelStart = -1
        lastKnownSelEnd = -1
        closeEmojiSearch(returnToEmojiGrid = false)
        resetComposingAndUndoState()
    }

    override fun onDestroy() {
        cancelClipboardCaptureRetry()
        clearTransientSensitiveClip(clearBar = false)
        try {
            clipboardManager?.removePrimaryClipChangedListener(primaryClipListener)
        } catch (_: Exception) {
        }
        screenshotObserver?.stopObserving()
        cancelVoiceDictation(returnToKeyboard = false)
        settingsJob?.cancel()
        dictReadyJob?.cancel()
        voiceObserverJob?.cancel()
        batchTranscribeJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    // -------------------------------------------------------------------------
    // Native Android 11+ Inline Autofill (Bitwarden / Passkeys / SMS OTPs)
    // -------------------------------------------------------------------------

    private fun clearInlineAutofillState() {
        inlineRequestGeneration++
        pendingInlineSuggestionsResponse = null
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

        val maxChipWidth = dp(300).coerceAtMost(
            (resources.displayMetrics.widthPixels * 0.75f).toInt().coerceAtLeast(dp(160))
        )
        val minSize = Size(dp(40), dp(32))
        val maxSize = Size(maxChipWidth, dp(42))

        // Provide multiple specs so providers like Bitwarden / GMS can style primary + pinned chips cleanly.
        val specs = List(3) {
            InlinePresentationSpec.Builder(minSize, maxSize)
                .setStyle(stylesBundle)
                .build()
        }

        return InlineSuggestionsRequest.Builder(specs)
            .setMaxSuggestionCount(6)
            .setSupportedLocales(LocaleList.getDefault())
            .build()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        val bar = topBar
        if (bar == null) {
            pendingInlineSuggestionsResponse = if (response.inlineSuggestions.isEmpty()) null else response
            return true
        }
        pendingInlineSuggestionsResponse = null
        renderInlineSuggestionsResponse(bar, response)
        return true
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun consumePendingInlineSuggestionsResponse() {
        val bar = topBar ?: return
        val pending = pendingInlineSuggestionsResponse ?: return
        pendingInlineSuggestionsResponse = null
        renderInlineSuggestionsResponse(bar, pending)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun renderInlineSuggestionsResponse(
        bar: PredictionToolbarView,
        response: InlineSuggestionsResponse
    ) {
        val gen = ++inlineRequestGeneration
        bar.clearInlineAutofillViews()

        val suggestions = response.inlineSuggestions
        if (suggestions.isEmpty()) {
            refreshSuggestions()
            return
        }

        val chipSize = Size(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val inflatedByIndex = arrayOfNulls<InlineContentView>(suggestions.size)
        for ((index, suggestion) in suggestions.withIndex()) {
            try {
                suggestion.inflate(this, chipSize, mainExecutor) { contentView ->
                    if (gen != inlineRequestGeneration || contentView == null || topBar !== bar) {
                        return@inflate
                    }
                    inflatedByIndex[index] = contentView
                    var insertPos = 0
                    for (i in 0 until index) {
                        if (inflatedByIndex[i] != null) insertPos++
                    }
                    bar.addInlineAutofillView(contentView, insertPos)
                }
            } catch (_: Exception) {
            }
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

        voiceObserverJob?.cancel()
        voiceObserverJob = scope.launch {
            launch {
                recorder.amplitude.collectLatest { amp ->
                    if (isVoiceRecording) {
                        topBar?.pushVoiceAmplitude(amp)
                        voicePanel?.pushAmplitude(amp)
                    }
                }
            }
            launch {
                recorder.elapsedMs.collectLatest { ms ->
                    if (isVoiceRecording && !isVoiceFinalizing) {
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
            cancelVoiceDictation(returnToKeyboard = false)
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
        clipboardPanel?.render(app.clipboardHistoryStore.getAll()) { entry ->
            app.clipboardHistoryStore.resolveImageFile(entry)
        }
    }

    // -------------------------------------------------------------------------
    // Tap Typing, Autocorrect, Swipe-to-Type, Backspace & Gestures
    // -------------------------------------------------------------------------

    private fun handleTextKey(text: String) {
        if (emojiSearchActive) {
            emojiSearchQuery.append(text.lowercase())
            if (keyboardView?.shiftState == ShiftState.SHIFTED) {
                keyboardView?.shiftState = ShiftState.OFF
            }
            refreshEmojiSearchResults()
            return
        }

        if (isVoiceRecording || isVoiceFinalizing) {
            stopVoiceForManualTyping(commitPartial = true)
        }

        val ic = currentInputConnection ?: return
        topBar?.clearQuickClipboard()
        topBar?.clearInlineAutofillViews()
        clearTransientUndoState()

        val eligibleForComposing = !isPasswordField && !isNoAutocorrectField
        val singleChar = if (text.length == 1) text[0] else null

        // Typing-time fallback re-attach: if user placed cursor inside/at end of an existing word
        // (e.g. "develop|" + "m" -> "developm") and editor didn't fire onUpdateSelection beforehand.
        if (eligibleForComposing &&
            wordComposer.isEmpty &&
            singleChar != null &&
            (singleChar.isLetter() || WordComposer.isApostrophe(singleChar))
        ) {
            val before = ic.getTextBeforeCursor(MAX_WORD_SCAN_CHARS, 0)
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

        val isWordChar = singleChar != null && (
            singleChar.isLetter() ||
                (WordComposer.isApostrophe(singleChar) && wordComposer.isNotEmpty && wordComposer.cursorOffset > 0)
            )
        if (isWordChar && eligibleForComposing) {
            punctuationAutoSpacer.reset()
            activeRevertRecord = null
            if (wordComposer.isEmpty) {
                val startOff = if (lastKnownSelStart >= 0 && lastKnownSelStart == lastKnownSelEnd) {
                    lastKnownSelStart
                } else {
                    -1
                }
                wordComposer.startNewWord(text, startOffset = startOff)
                markImeEdit()
                ic.setComposingText(wordComposer.word, 1)
            } else if (wordComposer.isCursorAtEnd) {
                if (wordComposer.attachedToIc) {
                    wordComposer.insertAtCursor(text)
                    markImeEdit()
                    ic.setComposingText(wordComposer.word, 1)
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
                if (prevStart >= 0) {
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
        val textAfter = ic.getTextAfterCursor(1, 0)
        val action = punctuationAutoSpacer.onNonWordKey(
            text = text,
            textBeforeCursor = effectiveBefore,
            hasComposing = wordComposer.isNotEmpty && wordComposer.isCursorAtEnd,
            autoSpaceEnabled = settings.autoSpaceAfterPunctuation,
            fieldEligible = isAutoSpaceEligibleField,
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
            stopVoiceForManualTyping(commitPartial = true)
        }

        val ic = currentInputConnection ?: return
        topBar?.clearQuickClipboard()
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
            !isPasswordField &&
            !isNoAutocorrectField &&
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

        if (hasVoiceComposing || isVoiceFinalizing) {
            stopVoiceForManualTyping(commitPartial = true)
        }

        val ic = currentInputConnection ?: return
        commitComposingBeforeNonWord()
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
        if (isVoiceRecording || isVoiceFinalizing) {
            stopVoiceForManualTyping(commitPartial = true)
        }
        commitComposingBeforeNonWord()
        punctuationAutoSpacer.reset()
        clearTransientUndoState()
        val keyCode = if (delta > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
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

        if (hasVoiceComposing || isVoiceFinalizing) {
            stopVoiceForManualTyping(commitPartial = true)
        }

        val ic = currentInputConnection ?: return
        topBar?.clearQuickClipboard()

        // 1. Immediate Backspace Undo of last autocorrection + suppress re-autocorrect on subsequent Space!
        val ac = lastAutocorrect
        if (ac != null && wordComposer.isEmpty) {
            lastAutocorrect = null
            autocorrectHistory.removeMostRecent(ac.originalWord, ac.correctedWord)
            autocorrectHistory.suppressWordInSession(ac.originalWord)
            activeRevertRecord = null
            punctuationAutoSpacer.reset()
            val deleteLen = ac.correctedWord.length + ac.trailingChar.length
            markImeEdit()
            ic.deleteSurroundingText(deleteLen, 0)
            if (!isNoLearningField && !isNoAutocorrectField) {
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
                if (wordComposer.isCursorAtEnd) {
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
            if (!isVoiceRecording && !isPasswordField && !isNoAutocorrectField) {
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

        if (hasVoiceComposing || isVoiceFinalizing) {
            stopVoiceForManualTyping(commitPartial = true)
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
        }
        punctuationAutoSpacer.reset()
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun handleSwipeCompleted(
        normalizedPath: List<SwipePoint>,
        appendTrailingSpace: Boolean = false
    ) {
        // Allow swipe everywhere EXCEPT true password fields!
        if (isPasswordField) return
        if (normalizedPath.size < 2) return

        if (isVoiceRecording || isVoiceFinalizing) {
            stopVoiceForManualTyping(commitPartial = true)
        }

        // Decode FIRST before touching InputConnection or composing buffer so a failed/invalid swipe
        // NEVER emits a stray space or destroys active composing text!
        val rawCandidates = app.swipeDecoder.decode(normalizedPath, limit = 3)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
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

        val prevWord = extractPreviousWordBeforeCurrent(ic, skipChars = inserted.length)
        recordWordIntoLm(topWord, prevWord, explicitlyProtected = false)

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
            val prevWord = extractPreviousWordBeforeCurrent(ic, skipChars = beforeLen)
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
            recordWordIntoLm(wordToCommit, prevWord, explicitlyProtected = false)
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

        // Case 1: Swapping a just-swiped word with candidate #2 or #3
        val sw = lastSwipe
        if (sw != null && wordComposer.isEmpty) {
            val replacement = if (sw.leadingSpaceAdded) " $word" else word
            markImeEdit()
            ic.deleteSurroundingText(sw.insertedLength, 0)
            ic.commitText(replacement, 1)
            lastSwipe = sw.copy(insertedLength = replacement.length)
            val prev = extractPreviousWordBeforeCurrent(ic, skipChars = replacement.length)
            recordWordIntoLm(word, prev, explicitlyProtected = false)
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
            val prevWord = extractPreviousWordBeforeCurrent(ic, skipChars = beforeLen)

            val textAfterFull = ic.getTextAfterCursor(afterLen + 2, 0)?.toString().orEmpty()
            val charAfterWord = textAfterFull.getOrNull(afterLen)
            val alreadyHasSpaceOrPunctAfter = charAfterWord != null &&
                (charAfterWord.isWhitespace() || charAfterWord in PunctuationAutoSpacer.AUTO_SPACE_PUNCTUATION)
            val appendTrailingSpace = !alreadyHasSpaceOrPunctAfter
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

            if (isRevertTap) {
                matchedRevert?.let { autocorrectHistory.remove(it) }
                autocorrectHistory.suppressWordInSession(word)
                recordWordIntoLm(word, prevWord, explicitlyProtected = true)
            } else if (tappedVerbatimLeft) {
                autocorrectHistory.suppressWordInSession(word)
                recordWordIntoLm(word, prevWord, explicitlyProtected = true)
            } else {
                recordWordIntoLm(word, prevWord, explicitlyProtected = false)
            }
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
        val prevWord = extractPreviousWordBeforeCurrent(ic, skipChars = 0)
        val textOut = if (needsLeading) " $word " else "$word "
        markImeEdit()
        ic.commitText(textOut, 1)
        punctuationAutoSpacer.markWordAutoSpace()
        clearTransientUndoState()

        recordWordIntoLm(word, prevWord, explicitlyProtected = false)
        if (keyboardView?.shiftState == ShiftState.SHIFTED) {
            keyboardView?.shiftState = ShiftState.OFF
        }
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun handleSuggestionForget(word: String) {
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
        val prevWord = extractPreviousWordBeforeCurrent(ic, skipChars = charsBefore)
        val sessionSuppressed = autocorrectHistory.isSuppressedInSession(raw)
        val effectiveAcEnabled = settings.autocorrectEnabled &&
            !isPasswordField &&
            !isNoAutocorrectField &&
            !wordComposer.autocorrectSuppressed &&
            !sessionSuppressed

        // Recompute fresh suggestions right at commit time so rapid typing never uses stale candidates
        val fresh = app.dictionaryEngine.suggestForComposing(
            rawInput = raw,
            previousWord = prevWord,
            autocorrectEnabled = effectiveAcEnabled
        )
        currentSuggestions = fresh

        val shouldReplace = wordComposer.shouldAutoApplyAutocorrect(
            allowAutocorrect = allowAutocorrect,
            autocorrectEnabled = settings.autocorrectEnabled && !isPasswordField && !isNoAutocorrectField,
            candidateAutoApply = fresh.autoApplyCenter,
            candidateWord = fresh.center,
            sessionSuppressed = sessionSuppressed
        )

        wordComposer.clear()
        activeRevertRecord = null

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
            recordWordIntoLm(replacement, prevWord, explicitlyProtected = false)
        } else {
            if (wasAttached) {
                ic.commitText(raw + trailing, 1)
            } else {
                ic.commitText(trailing, 1)
            }
            lastAutocorrect = null
            if (wasModified) {
                recordWordIntoLm(raw, prevWord, explicitlyProtected = false)
            }
        }
    }

    private fun commitComposingBeforeNonWord() {
        if (wordComposer.isEmpty) return
        val ic = currentInputConnection
        val raw = wordComposer.word
        val wasAttached = wordComposer.attachedToIc
        val charsBefore = wordComposer.charsBeforeCursor
        val wasModified = wordComposer.modifiedSinceAttach
        wordComposer.clear()
        activeRevertRecord = null
        if (ic != null) {
            val prev = if (wasModified) extractPreviousWordBeforeCurrent(ic, skipChars = charsBefore) else null
            if (wasAttached) {
                markImeEdit()
                ic.finishComposingText()
            }
            if (wasModified) {
                recordWordIntoLm(raw, prev, explicitlyProtected = false)
            }
        }
    }

    private fun recordWordIntoLm(word: String, previousWord: String?, explicitlyProtected: Boolean) {
        if (isNoLearningField || isNoAutocorrectField || !app.dictionaryEngine.isLoaded) return
        val nowMs = System.currentTimeMillis()
        if (explicitlyProtected) {
            app.dictionaryEngine.protectWordFromAutocorrect(word, nowMs)
            app.dictionaryEngine.learnWord(word, previousWord, nowMs, explicitlyProtected = true)
            scope.launch {
                app.personalLanguageModelDb.protectWord(word, nowMs)
                app.personalLanguageModelDb.recordWord(word, previousWord, nowMs, explicitlyProtected = true)
            }
        } else {
            app.dictionaryEngine.learnWord(word, previousWord, nowMs, explicitlyProtected = false)
            scope.launch {
                app.personalLanguageModelDb.recordWord(word, previousWord, nowMs, explicitlyProtected = false)
            }
        }
    }

    private fun refreshSuggestions() {
        val settings = app.settingsRepository.settings.value
        val bar = topBar ?: return

        if (isPasswordField || !settings.predictionsEnabled) {
            activeRevertRecord = null
            currentSuggestions = PredictionBarSuggestions()
            bar.setPredictions(currentSuggestions, enabled = false)
            return
        }

        val ic = currentInputConnection
        val prevWord = if (ic != null) {
            extractPreviousWordBeforeCurrent(ic, skipChars = wordComposer.charsBeforeCursor)
        } else {
            null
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
                !isNoAutocorrectField &&
                wordComposer.modifiedSinceAttach &&
                wordComposer.isCursorAtEnd &&
                !suppressed

            val base = app.dictionaryEngine.suggestForComposing(
                rawInput = currentWord,
                previousWord = prevWord,
                autocorrectEnabled = allowAutoApply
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
            currentSuggestions = app.dictionaryEngine.suggestNextWords(prevWord, capitalize = capNext)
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
        if (!settings.autoCapitalization || isPasswordField || isNoAutocorrectField || info == null || ic == null) {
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
        lastCapturedImageEntry = entry
        lastCapturedImageTimeMs = System.currentTimeMillis()
        if (activePanel == ActivePanel.CLIPBOARD) {
            renderClipboardPanel()
        }
        if (showQuickChip) {
            maybeShowQuickClipboardChip()
        }
    }

    private fun maybeShowQuickClipboardChip() {
        val editorInfo = currentInputEditorInfo
        val fieldBlocked = activePanel != ActivePanel.KEYBOARD ||
            editorInfo?.inputType == InputType.TYPE_NULL
        if (fieldBlocked) {
            activeQuickClipKind = QuickClipKind.NONE
            topBar?.clearQuickClipboard()
            return
        }
        if (wordComposer.isNotEmpty && wordComposer.modifiedSinceAttach) {
            return
        }

        val now = System.currentTimeMillis()

        // 1. Fresh screenshot / copied image candidate (within 60s, non-password fields accepting image/*)
        val imgEntry = lastCapturedImageEntry
        val imgAge = now - lastCapturedImageTimeMs
        val imageFile = if (!isPasswordField &&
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

        // 2. Transient sensitive clip candidate (within 60s, never persisted, masked as "Paste ••••")
        val sensitiveText = transientSensitiveClipText
        val sensitiveAge = now - transientSensitiveClipTimeMs
        val sensitiveEligible = !sensitiveText.isNullOrEmpty() &&
            transientSensitiveClipSignature != dismissedQuickClipSignature &&
            sensitiveAge in 0..SENSITIVE_CLIP_TTL_MS
        if (!sensitiveEligible && sensitiveText != null && sensitiveAge > SENSITIVE_CLIP_TTL_MS) {
            clearTransientSensitiveClip(clearBar = false, markExpired = true)
        }
        val sensitiveTime = if (sensitiveEligible) transientSensitiveClipTimeMs else Long.MIN_VALUE

        // 3. Regular text clip candidate (within 2 minutes, non-password fields)
        val regularText = lastCapturedClipText
        val clipAge = now - lastCapturedClipTimeMs
        val regularEligible = !isPasswordField &&
            !regularText.isNullOrEmpty() &&
            lastCapturedClipSignature != dismissedQuickClipSignature &&
            clipAge in 0..QUICK_TEXT_CLIP_TTL_MS
        val regularTime = if (regularEligible) lastCapturedClipTimeMs else Long.MIN_VALUE

        // Show whichever eligible fresh clipboard item is most recent
        val bestTime = maxOf(imageTime, sensitiveTime, regularTime)
        when {
            bestTime == Long.MIN_VALUE -> {
                activeQuickClipKind = QuickClipKind.NONE
                topBar?.clearQuickClipboard()
            }
            bestTime == sensitiveTime && sensitiveText != null -> {
                activeQuickClipKind = QuickClipKind.SENSITIVE_TEXT
                topBar?.setQuickClipboardText(sensitiveText, isSensitive = true)
            }
            bestTime == imageTime && imgEntry != null && imageFile != null -> {
                val thumb = ScreenshotClipboardObserver.decodeThumbnail(imageFile, dp(36))
                activeQuickClipKind = QuickClipKind.IMAGE
                topBar?.setQuickClipboardImage(imgEntry, thumb)
            }
            bestTime == regularTime && !regularText.isNullOrEmpty() -> {
                activeQuickClipKind = QuickClipKind.TEXT
                topBar?.setQuickClipboardText(regularText, isSensitive = false)
            }
            else -> {
                activeQuickClipKind = QuickClipKind.NONE
                topBar?.clearQuickClipboard()
            }
        }
    }

    private fun markQuickTextClipConsumed(pastedText: String) {
        if (transientSensitiveClipText != null && transientSensitiveClipText == pastedText) {
            dismissedQuickClipSignature = transientSensitiveClipSignature
            clearTransientSensitiveClip(clearBar = false)
        } else if (lastCapturedClipText == pastedText) {
            dismissedQuickClipSignature = lastCapturedClipSignature
        }
        activeQuickClipKind = QuickClipKind.NONE
    }

    private fun dismissCurrentQuickClipboard() {
        when (activeQuickClipKind) {
            QuickClipKind.IMAGE -> {
                lastCapturedImageEntry?.let { dismissedQuickImageId = it.id }
            }
            QuickClipKind.SENSITIVE_TEXT -> {
                dismissedQuickClipSignature = transientSensitiveClipSignature
                clearTransientSensitiveClip(clearBar = false)
            }
            QuickClipKind.TEXT -> {
                dismissedQuickClipSignature = lastCapturedClipSignature
            }
            QuickClipKind.NONE -> {
                lastCapturedImageEntry?.let { dismissedQuickImageId = it.id }
                lastCapturedClipSignature?.let { dismissedQuickClipSignature = it }
            }
        }
        activeQuickClipKind = QuickClipKind.NONE
    }

    private fun commitImageClip(entry: ClipboardEntry): Boolean {
        val ic = currentInputConnection ?: return false
        val editorInfo = currentInputEditorInfo ?: return false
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
        punctuationAutoSpacer.reset()
        clearTransientUndoState()
        topBar?.clearQuickClipboard()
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
        val liveMode = settings.liveStreamingDictation

        hasVoiceComposing = false
        voiceSegmentNeedsLeadingSpace = false
        voiceTurnCommittedText.setLength(0)
        isVoiceFinalizing = false

        if (liveMode) {
            val coordinator = StreamingDictationCoordinator(
                scope = scope,
                segmenter = StreamingVoiceSegmenter(),
                transcribeFn = { samples ->
                    app.transcriptionEngine.transcribe(samples, trimSilence = true).text
                },
                onPartialText = { _, partialText ->
                    applyVoicePartial(partialText)
                },
                onCommitText = { _, committedText ->
                    applyVoiceCommit(committedText)
                },
                onError = { err ->
                    topBar?.showTransientFeedback("Voice error: ${err.message ?: "failed"}")
                },
                onFinished = {
                    finishVoiceAndReturnToQwerty()
                }
            )
            streamingCoordinator = coordinator
            coordinator.start()

            val started = recorder.start(onFrame = { frame ->
                coordinator.onAudioFrame(frame)
            })
            if (!started) {
                coordinator.cancel()
                streamingCoordinator = null
                topBar?.setVoiceState(isRecording = false, isFinalizing = false)
                topBar?.showTransientFeedback("Microphone busy or unavailable")
                return
            }
            isVoiceRecording = true
            topBar?.setVoiceState(isRecording = true, isFinalizing = false)
        } else {
            val started = recorder.start()
            if (!started) {
                topBar?.setVoiceState(isRecording = false, isFinalizing = false)
                topBar?.showTransientFeedback("Microphone busy or unavailable")
                return
            }
            isVoiceRecording = true
            topBar?.setVoiceState(isRecording = true, isFinalizing = false)
        }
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
            coordinator.stopAndFinish()
        } else {
            val samples = recorder.stop()
            batchTranscribeJob?.cancel()
            batchTranscribeJob = scope.launch {
                try {
                    val result = app.transcriptionEngine.transcribe(samples)
                    if (result.text.isNotEmpty()) {
                        commitVoiceWithSmartSpacing(result.text, appendTrailingSpace = false)
                    }
                } catch (e: Exception) {
                    topBar?.showTransientFeedback("Voice error: ${e.message ?: "failed"}")
                } finally {
                    finishVoiceAndReturnToQwerty()
                }
            }
        }
    }

    private fun cancelVoiceDictation(returnToKeyboard: Boolean) {
        isVoiceRecording = false
        isVoiceFinalizing = false
        recorder.cancel()
        streamingCoordinator?.cancel()
        streamingCoordinator = null
        batchTranscribeJob?.cancel()
        batchTranscribeJob = null

        if (hasVoiceComposing) {
            currentInputConnection?.let { ic ->
                markImeEdit()
                ic.setComposingText("", 1)
                ic.finishComposingText()
            }
            hasVoiceComposing = false
        }

        // Revert any live-streamed segments already committed during this dictation turn
        // only when the text immediately before the cursor still matches verbatim.
        if (voiceTurnCommittedText.isNotEmpty()) {
            val committed = voiceTurnCommittedText.toString()
            currentInputConnection?.let { ic ->
                val before = ic.getTextBeforeCursor(committed.length, 0)?.toString()
                if (before == committed) {
                    markImeEdit()
                    ic.deleteSurroundingText(committed.length, 0)
                }
            }
            voiceTurnCommittedText.setLength(0)
        }

        voiceSegmentNeedsLeadingSpace = false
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

    private fun stopVoiceForManualTyping(commitPartial: Boolean) {
        if (!isVoiceRecording && !isVoiceFinalizing) return
        isVoiceRecording = false
        isVoiceFinalizing = false
        recorder.cancel()
        streamingCoordinator?.cancel()
        streamingCoordinator = null
        batchTranscribeJob?.cancel()
        batchTranscribeJob = null

        if (hasVoiceComposing) {
            currentInputConnection?.let { ic ->
                markImeEdit()
                if (commitPartial) {
                    ic.finishComposingText()
                } else {
                    ic.setComposingText("", 1)
                    ic.finishComposingText()
                }
            }
            hasVoiceComposing = false
        }
        voiceSegmentNeedsLeadingSpace = false
        voiceTurnCommittedText.setLength(0)
        voicePanel?.setRecordingVisual(isRecording = false, isFinalizing = false)
        topBar?.setVoiceState(isRecording = false, isFinalizing = false)
    }

    private fun applyVoicePartial(text: String) {
        if (!isVoiceRecording || isVoiceFinalizing || text.isEmpty()) return
        val ic = currentInputConnection ?: return
        if (!hasVoiceComposing) {
            voiceSegmentNeedsLeadingSpace = checkNeedsLeadingSpace(ic)
        }
        val formatted = if (voiceSegmentNeedsLeadingSpace) " $text" else text
        ic.setComposingText(formatted, 1)
        hasVoiceComposing = true
    }

    private fun applyVoiceCommit(text: String) {
        val ic = currentInputConnection ?: return
        if (text.isEmpty()) {
            if (hasVoiceComposing) {
                ic.setComposingText("", 1)
                ic.finishComposingText()
                hasVoiceComposing = false
            }
            voiceSegmentNeedsLeadingSpace = false
            return
        }
        if (!hasVoiceComposing) {
            voiceSegmentNeedsLeadingSpace = checkNeedsLeadingSpace(ic)
        }
        val formatted = if (voiceSegmentNeedsLeadingSpace) " $text" else text
        val out = if (isVoiceFinalizing) formatted else "$formatted "
        markImeEdit()
        ic.commitText(out, 1)
        voiceTurnCommittedText.append(out)
        hasVoiceComposing = false
        voiceSegmentNeedsLeadingSpace = false
    }

    private fun finishVoiceAndReturnToQwerty() {
        isVoiceRecording = false
        isVoiceFinalizing = false
        streamingCoordinator = null
        if (hasVoiceComposing) {
            currentInputConnection?.finishComposingText()
            hasVoiceComposing = false
        }
        voiceSegmentNeedsLeadingSpace = false
        voiceTurnCommittedText.setLength(0)
        voicePanel?.setRecordingVisual(isRecording = false, isFinalizing = false)
        topBar?.setVoiceState(isRecording = false, isFinalizing = false)
        if (activePanel != ActivePanel.KEYBOARD) {
            switchPanel(ActivePanel.KEYBOARD)
        }
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun checkNeedsLeadingSpace(ic: InputConnection): Boolean {
        val before = ic.getTextBeforeCursor(1, 0)
        return !before.isNullOrEmpty() &&
            !before[0].isWhitespace() &&
            before[0] !in charArrayOf('(', '[', '{', '"', '\'', '\n')
    }

    private fun commitVoiceWithSmartSpacing(text: String, appendTrailingSpace: Boolean) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(1, 0)
        val needsLeadingSpace = !before.isNullOrEmpty() &&
            !before[0].isWhitespace() &&
            before[0] !in charArrayOf('(', '[', '{', '"', '\'', '\n')
        val prefix = if (needsLeadingSpace) " " else ""
        val suffix = if (appendTrailingSpace) " " else ""
        markImeEdit()
        ic.commitText(prefix + text + suffix, 1)
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun markImeEdit() {
        ignoreSelectionUpdatesUntilMs = SystemClock.uptimeMillis() + 200L
    }

    private fun absDelta(a: Int, b: Int): Int = if (a >= b) a - b else b - a

    private fun pasteText(text: String) {
        val ic = currentInputConnection ?: return
        commitComposingBeforeNonWord()
        punctuationAutoSpacer.reset()
        clearTransientUndoState()
        markImeEdit()
        ic.commitText(text, 1)
        updateAutoCapitalization()
        refreshSuggestions()
    }

    private fun scheduleClipboardCaptureRetry(showQuickChip: Boolean, attempt: Int = 0) {
        cancelClipboardCaptureRetry()
        val delayMs = if (attempt == 0) CLIPBOARD_RETRY_DELAY_MS else CLIPBOARD_SECOND_RETRY_DELAY_MS
        val runnable = Runnable {
            pendingClipRetryRunnable = null
            if (!isInputViewShown && activePanel != ActivePanel.CLIPBOARD) return@Runnable
            val shouldShow = showQuickChip && activePanel == ActivePanel.KEYBOARD
            val captured = captureCurrentPrimaryClip(showQuickChip = shouldShow)
            if (!captured && attempt == 0 && (pendingClipChangeWhileHidden || activePanel == ActivePanel.CLIPBOARD)) {
                scheduleClipboardCaptureRetry(showQuickChip = shouldShow, attempt = 1)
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

    private fun setTransientSensitiveClip(
        text: String,
        effectiveTimeMs: Long,
        signature: String,
        nowMs: Long
    ) {
        clearSensitiveClipRunnable?.let { mainHandler.removeCallbacks(it) }
        transientSensitiveClipText = text
        transientSensitiveClipTimeMs = effectiveTimeMs
        transientSensitiveClipSignature = signature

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
        if (markExpired && transientSensitiveClipSignature != null) {
            dismissedQuickClipSignature = transientSensitiveClipSignature
        }
        transientSensitiveClipText = null
        transientSensitiveClipTimeMs = 0L
        transientSensitiveClipSignature = null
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

    private fun resolveEffectiveClipTimeMs(
        clipTimestampMs: Long,
        nowMs: Long,
        observedLiveChange: Boolean
    ): Long {
        if (clipTimestampMs > 0L) {
            return if (clipTimestampMs > nowMs) nowMs else clipTimestampMs
        }
        return if (observedLiveChange) nowMs else 0L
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

            val wasPending = pendingClipChangeWhileHidden
            pendingClipChangeWhileHidden = false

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
                        hasCompletedInitialClipSync = true
                        screenshotObserver?.captureImageFromUriAsync(uri, imageMime, label = "Copied image")
                        return true
                    }
                }
            }

            val text = extractClipText(clip)
            if (text.isEmpty()) {
                hasCompletedInitialClipSync = true
                return true
            }

            val signature = ClipboardHistoryStore.buildClipSignature(clipTimestampMs, text, isSensitive)

            // Sensitive clips (OTPs / tokens / passwords): NEVER persist to disk in ClipboardHistoryStore,
            // but offer a transient in-memory masked quick-paste pill ("Paste ••••") that auto-clears on paste or 60s.
            if (isSensitive) {
                val isNewObservation = signature != transientSensitiveClipSignature
                val observedLive = fromListener || wasPending || (hasCompletedInitialClipSync && isNewObservation)
                val isFresh = ClipboardHistoryStore.isClipFresh(
                    clipTimestampMs = clipTimestampMs,
                    nowMs = now,
                    maxAgeMs = SENSITIVE_CLIP_TTL_MS,
                    observedLiveChange = observedLive
                )
                val effectiveTimeMs = resolveEffectiveClipTimeMs(clipTimestampMs, now, observedLive)
                hasCompletedInitialClipSync = true
                if (isFresh && signature != dismissedQuickClipSignature && (isNewObservation || transientSensitiveClipText == null)) {
                    setTransientSensitiveClip(text, effectiveTimeMs, signature, now)
                    if (showQuickChip) {
                        maybeShowQuickClipboardChip()
                    }
                }
                return true
            }

            // Regular (non-sensitive) text clip
            val isSameAsLastInMemory = signature == lastCapturedClipSignature
            if (isSameAsLastInMemory && !fromListener && !wasPending) {
                hasCompletedInitialClipSync = true
                return true
            }

            val alreadyInStore = if (clipTimestampMs > 0L) {
                app.clipboardHistoryStore.hasTextClip(text, minTimestampMs = clipTimestampMs)
            } else {
                app.clipboardHistoryStore.hasTextClip(text)
            }

            val detectedChangeWithoutTimestamp = clipTimestampMs <= 0L &&
                hasCompletedInitialClipSync &&
                !alreadyInStore &&
                text != lastCapturedClipText
            val observedLive = fromListener || wasPending || detectedChangeWithoutTimestamp
            val effectiveTimeMs = resolveEffectiveClipTimeMs(clipTimestampMs, now, observedLive)
            val isFresh = ClipboardHistoryStore.isClipFresh(
                clipTimestampMs = clipTimestampMs,
                nowMs = now,
                maxAgeMs = QUICK_TEXT_CLIP_TTL_MS,
                observedLiveChange = observedLive
            )

            // Always persist unseen clips or newly re-copied clips into ClipboardHistoryStore
            if (!alreadyInStore || observedLive) {
                val storeTimestampMs = if (effectiveTimeMs > 0L) effectiveTimeMs else now
                app.clipboardHistoryStore.addClip(text, nowMs = storeTimestampMs)
            }

            // A new non-sensitive primary clip supersedes any stale transient sensitive clip
            if (!isSameAsLastInMemory || observedLive) {
                clearTransientSensitiveClip(clearBar = false)
            }

            lastCapturedClipText = text
            lastCapturedClipSignature = signature
            lastCapturedClipTimeMs = effectiveTimeMs
            hasCompletedInitialClipSync = true

            if (showQuickChip && isFresh) {
                maybeShowQuickClipboardChip()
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

    private fun extractPreviousWordBeforeCurrent(ic: InputConnection, skipChars: Int): String? {
        val raw = ic.getTextBeforeCursor(skipChars + 40, 0)?.toString() ?: return null
        if (raw.length <= skipChars) return null
        val prefix = raw.substring(0, raw.length - skipChars).trimEnd()
        if (prefix.isEmpty()) return null
        val lastCh = prefix.last()
        if (lastCh in charArrayOf('.', '!', '?', '\n')) return null

        var start = prefix.length
        while (start > 0 && (prefix[start - 1].isLetterOrDigit() || prefix[start - 1] == '\'')) {
            start--
        }
        val token = prefix.substring(start)
        return token.ifEmpty { null }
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
        if (info == null) {
            isPasswordField = false
            isNoLearningField = false
            isNoAutocorrectField = false
            isAutoSpaceEligibleField = true
            return
        }
        val inputType = info.inputType
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val flags = inputType and InputType.TYPE_MASK_FLAGS

        isPasswordField = when (cls) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
        val noSuggestions = cls == InputType.TYPE_CLASS_TEXT &&
            (flags and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0

        isNoLearningField = isPasswordField || noSuggestions
        isNoAutocorrectField = isPasswordField || (
            cls == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_URI ||
                    variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                    variation == InputType.TYPE_TEXT_VARIATION_FILTER
                )
            )
        isAutoSpaceEligibleField = PunctuationAutoSpacer.isInputTypeEligible(inputType)
    }

    private fun tryAttachWordAtCursor(
        ic: InputConnection,
        cursorPos: Int,
        includeTrailingApostrophe: Boolean = false
    ): Boolean {
        if (isPasswordField || isNoAutocorrectField) return false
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

    private fun resetComposingAndUndoState() {
        wordComposer.clear()
        activeRevertRecord = null
        clearTransientUndoState()
        punctuationAutoSpacer.reset()
    }

    private fun clearTransientUndoState() {
        lastAutocorrect = null
        lastSwipe = null
    }

    private fun openMainApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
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
        private const val CLIPBOARD_RETRY_DELAY_MS = 150L
        private const val CLIPBOARD_SECOND_RETRY_DELAY_MS = 250L
        private const val QUICK_TEXT_CLIP_TTL_MS = 120_000L
        private const val QUICK_IMAGE_CLIP_TTL_MS = 60_000L
        private const val SENSITIVE_CLIP_TTL_MS = 60_000L
        private const val EXTRA_IS_SENSITIVE_COMPAT = "android.content.extra.IS_SENSITIVE"
    }
}
