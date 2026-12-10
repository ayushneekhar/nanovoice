package com.nanovoice.app.ime.panels

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.inline.InlineContentView
import androidx.annotation.RequiresApi
import com.nanovoice.app.R
import com.nanovoice.app.ime.KeyboardTheme
import com.nanovoice.app.ime.WaveformView
import com.nanovoice.app.keyboard.clipboard.ClipboardEntry
import com.nanovoice.app.keyboard.dict.PredictionBarSuggestions

enum class ActivePanel {
    KEYBOARD,
    CLIPBOARD,
    EMOJI,
    CURSOR_EDIT,
    VOICE
}

/**
 * Top bar matching SwiftKey + NanoVoice design:
 * 1. Collapsible clean Toolbar (Clipboard · Emoji · Cursor/Text Edit · Resize · Settings) — zero bloat.
 * 2. Always-visible Prediction Strip:
 *    [^ toolbar toggle] | [Left | Center (bold + mint autocorrect highlight) | Right]
 *    OR [Quick text/screenshot paste chip] OR [Inline Autofill chips] | [Pinned Top-Right Mic]
 */
class PredictionToolbarView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onToggleToolbarExpanded(expanded: Boolean)
        fun onSelectPanel(panel: ActivePanel)
        fun onToggleResizeBar()
        fun onOpenSettings()
        fun onMicTap()
        fun onVoiceCancel()
        fun onVoiceDone()
        fun onSuggestionTap(slotIndex: Int, word: String)
        fun onSuggestionLongPress(word: String)
        fun onEmojiSuggestionTap(emoji: String)
        fun onQuickClipboardPasteText(text: String)
        fun onQuickClipboardPasteImage(entry: ClipboardEntry)
        fun onDismissQuickClipboard()
        fun onDismissInlineAutofill()
    }

    var listener: Listener? = null

    private val handler = Handler(Looper.getMainLooper())
    private var toolbarExpanded = false
    private var activePanel = ActivePanel.KEYBOARD
    private var isResizeActive = false
    private var isVoiceActive = false
    private var isVoiceFinalizing = false
    private var currentSuggestions = PredictionBarSuggestions()

    private var quickClipboardText: String? = null
    private var quickClipboardIsSensitive = false
    private var quickClipboardImageEntry: ClipboardEntry? = null
    private var hasInlineAutofill = false

    val isShowingSensitiveQuickClipboard: Boolean
        get() = quickClipboardIsSensitive && !quickClipboardText.isNullOrEmpty()

    // Toolbar row (collapsible)
    private val toolbarRow: LinearLayout
    private val clipboardBtn: ImageButton
    private val emojiBtn: ImageButton
    private val cursorBtn: ImageButton
    private val resizeBtn: ImageButton
    private val settingsBtn: ImageButton

    // Prediction strip row (always visible)
    private val chevronBtn: ImageButton
    private val centerContainer: FrameLayout
    private val suggestionsRow: LinearLayout
    private val slotLeft: TextView
    private val slotCenter: TextView
    private val slotRight: TextView
    private val slotEmoji: TextView

    // Quick 1-tap text or screenshot thumbnail clipboard pill
    private val quickClipRow: LinearLayout
    private val quickClipPill: QuickClipPillLayout
    private val quickClipThumb: ImageView
    private val quickClipLabel: TextView
    private val dismissClipBtn: ImageButton

    // Inline Autofill strip (Bitwarden / Passkeys / SMS OTPs)
    private val inlineAutofillRow: LinearLayout
    private val inlineClipContainer: FrameLayout
    private val inlineScrollView: HorizontalScrollView
    private val inlineChipHost: LinearLayout

    // Inline voice dictation visualizer row (Hex Android-style dark rounded pill + dot-matrix wave)
    private val voiceBarRow: FrameLayout
    private val voicePillContainer: FrameLayout
    private val voiceWaveform: WaveformView

    // Transient feedback banner
    private val feedbackBanner: TextView

    // Pinned top-right NanoVoice Mic button (idle mode)
    private val micBtn: FrameLayout
    private val micIcon: ImageView
    private val micSpinner: ProgressBar

    // Hex-style circular Cancel (×) and Done (✓) buttons on the right during active dictation
    private val voiceCancelBtn: FrameLayout
    private val voiceDoneBtn: FrameLayout
    private val voiceDoneIcon: ImageView
    private val voiceDoneSpinner: ProgressBar

    private val clearFeedbackRunnable = Runnable {
        feedbackBanner.visibility = View.GONE
        syncCenterVisibility()
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(KeyboardTheme.TOP_BAR_BG)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

        // --- 1. Expandable Toolbar (Clipboard · Emoji · Cursor · Resize · Settings) ---
        toolbarRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(KeyboardTheme.TOOLBAR_BG)
            visibility = View.GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(42))
            setPadding(dp(8), dp(2), dp(8), dp(2))
        }

        clipboardBtn = createToolbarIcon(R.drawable.ic_clipboard, "Clipboard history") {
            toggleOrSelectPanel(ActivePanel.CLIPBOARD)
        }
        emojiBtn = createToolbarIcon(R.drawable.ic_emoji, "Emoji picker") {
            toggleOrSelectPanel(ActivePanel.EMOJI)
        }
        cursorBtn = createToolbarIcon(R.drawable.ic_cursor_edit, "Cursor and text edit") {
            toggleOrSelectPanel(ActivePanel.CURSOR_EDIT)
        }
        resizeBtn = createToolbarIcon(R.drawable.ic_resize, "Resize keyboard") {
            listener?.onToggleResizeBar()
        }
        settingsBtn = createToolbarIcon(R.drawable.ic_settings, "NanoVoice settings") {
            listener?.onOpenSettings()
        }

        toolbarRow.addView(clipboardBtn)
        toolbarRow.addView(emojiBtn)
        toolbarRow.addView(cursorBtn)
        toolbarRow.addView(resizeBtn)
        toolbarRow.addView(settingsBtn)
        addView(toolbarRow)

        val toolbarDivider = View(context).apply {
            setBackgroundColor(KeyboardTheme.DIVIDER)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 1)
        }
        addView(toolbarDivider)

        // --- 2. Prediction / Suggestion Bar (Always visible, 44dp) ---
        val predBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(44))
            setPadding(dp(4), dp(1), dp(6), dp(1))
        }

        chevronBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_chevron_down)
            rotation = 180f // Collapsed by default: point UP (^) to indicate expanding toolbar upward
            contentDescription = "Toggle toolbar"
            background = pillBg(0x00000000, dp(10).toFloat())
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LayoutParams(dp(36), dp(36))
            setOnClickListener {
                setToolbarExpanded(!toolbarExpanded)
                listener?.onToggleToolbarExpanded(toolbarExpanded)
            }
        }
        predBar.addView(chevronBtn)

        centerContainer = FrameLayout(context).apply {
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        }

        // 2a. 3-slot prediction row
        suggestionsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        slotLeft = createSuggestionSlot(isCenter = false, slotIndex = 0)
        slotCenter = createSuggestionSlot(isCenter = true, slotIndex = 1)
        slotRight = createSuggestionSlot(isCenter = false, slotIndex = 2)
        slotEmoji = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            background = pillBg(KeyboardTheme.ACCENT_SOFT, dp(10).toFloat(), KeyboardTheme.ACCENT_BORDER)
            visibility = View.GONE
            contentDescription = "Insert suggested emoji"
            layoutParams = LayoutParams(dp(38), dp(34)).apply {
                marginStart = dp(4)
                marginEnd = dp(2)
            }
            setOnClickListener {
                val em = text?.toString().orEmpty()
                if (em.isNotEmpty()) {
                    listener?.onEmojiSuggestionTap(em)
                }
            }
        }

        suggestionsRow.addView(slotLeft)
        suggestionsRow.addView(createVerticalDivider())
        suggestionsRow.addView(slotCenter)
        suggestionsRow.addView(createVerticalDivider())
        suggestionsRow.addView(slotRight)
        suggestionsRow.addView(slotEmoji)
        centerContainer.addView(suggestionsRow)

        // 2b. Quick 1-tap text OR compact screenshot thumbnail clipboard pill
        // Both text/sensitive and screenshot pills tightly WRAP_CONTENT (capped to available width
        // with ellipsis for long text) and embed the dismiss '×' cleanly inside the right edge of the pill.
        quickClipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(4), 0, dp(4), 0)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        quickClipPill = QuickClipPillLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(3), 0)
            background = pillBg(KeyboardTheme.KEY_BG, dp(15).toFloat(), KeyboardTheme.ACCENT_BORDER)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(30))
            setOnClickListener {
                val imgEntry = quickClipboardImageEntry
                val txt = quickClipboardText
                clearQuickClipboard()
                if (imgEntry != null) {
                    listener?.onQuickClipboardPasteImage(imgEntry)
                } else if (!txt.isNullOrEmpty()) {
                    listener?.onQuickClipboardPasteText(txt)
                }
            }
        }
        quickClipThumb = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(5).toFloat())
                }
            }
            layoutParams = LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(5) }
        }
        quickClipLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(KeyboardTheme.TEXT_PRIMARY)
            maxLines = 1
            minWidth = 0
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }
        dismissClipBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_close)
            contentDescription = "Dismiss clipboard suggestion"
            setColorFilter(KeyboardTheme.TEXT_SECONDARY)
            background = null
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(6), dp(7), dp(6), dp(7))
            layoutParams = LayoutParams(dp(28), LayoutParams.MATCH_PARENT).apply { marginStart = dp(2) }
            setOnClickListener {
                clearQuickClipboard()
                listener?.onDismissQuickClipboard()
            }
        }
        quickClipPill.addView(quickClipThumb)
        quickClipPill.addView(quickClipLabel)
        quickClipPill.addView(dismissClipBtn)

        quickClipRow.addView(quickClipPill)
        centerContainer.addView(quickClipRow)

        // 2c. Android Inline Autofill strip
        inlineAutofillRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        inlineClipContainer = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            InlineContentClipContainer(context)
        } else {
            FrameLayout(context)
        }).apply {
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        }
        inlineScrollView = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        inlineChipHost = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(4), 0)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        inlineScrollView.addView(inlineChipHost)
        inlineClipContainer.addView(inlineScrollView)
        val dismissInlineBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_close)
            contentDescription = "Dismiss autofill suggestions"
            setColorFilter(KeyboardTheme.TEXT_SECONDARY)
            background = null
            layoutParams = LayoutParams(dp(28), dp(28)).apply { marginStart = dp(2) }
            setOnClickListener {
                clearInlineAutofillViews()
                listener?.onDismissInlineAutofill()
            }
        }
        inlineAutofillRow.addView(inlineClipContainer)
        inlineAutofillRow.addView(dismissInlineBtn)
        centerContainer.addView(inlineAutofillRow)

        // 2d. Inline voice dictation visualizer row (Hex Android-style dark rounded pill + dot-matrix wave)
        // Left chevron hides while dictating so this pill spans cleanly from the left edge
        // all the way to the two circular action buttons (× / ✓) on the right.
        voiceBarRow = FrameLayout(context).apply {
            visibility = View.GONE
            setPadding(dp(4), 0, dp(8), 0)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        voicePillContainer = FrameLayout(context).apply {
            background = pillBg(VOICE_PILL_BG, dp(999).toFloat(), VOICE_PILL_BORDER)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(34),
                Gravity.CENTER_VERTICAL
            )
        }
        voiceWaveform = WaveformView(context).apply {
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        voicePillContainer.addView(voiceWaveform)
        voiceBarRow.addView(voicePillContainer)
        centerContainer.addView(voiceBarRow)

        // 2e. Transient feedback banner
        feedbackBanner = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(KeyboardTheme.ACCENT)
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        centerContainer.addView(feedbackBanner)

        predBar.addView(centerContainer)

        // Pinned top-right NanoVoice Mic button
        micBtn = FrameLayout(context).apply {
            layoutParams = LayoutParams(dp(36), dp(34)).apply { marginStart = dp(4) }
            background = pillBg(KeyboardTheme.ACCENT_SOFT, dp(10).toFloat(), KeyboardTheme.ACCENT_BORDER)
            isClickable = true
            isFocusable = true
            contentDescription = "Start NanoVoice live dictation"
            setOnClickListener { listener?.onMicTap() }
        }
        micIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_mic)
            setColorFilter(KeyboardTheme.ACCENT)
            layoutParams = FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER)
        }
        micSpinner = ProgressBar(context).apply {
            isIndeterminate = true
            visibility = View.GONE
            indeterminateTintList = ColorStateList.valueOf(KeyboardTheme.ACCENT)
            layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
        }
        micBtn.addView(micIcon)
        micBtn.addView(micSpinner)
        predBar.addView(micBtn)

        // Hex-style circular Cancel (×) and Done (✓) buttons on the right during active dictation
        voiceCancelBtn = FrameLayout(context).apply {
            layoutParams = LayoutParams(dp(34), dp(34))
            background = circleBg(VOICE_ACTION_BTN_BG)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            contentDescription = "Cancel dictation"
            setOnClickListener { listener?.onVoiceCancel() }
        }
        val cancelIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(VOICE_CANCEL_ICON_COLOR)
            layoutParams = FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER)
        }
        voiceCancelBtn.addView(cancelIcon)
        predBar.addView(voiceCancelBtn)

        voiceDoneBtn = FrameLayout(context).apply {
            layoutParams = LayoutParams(dp(34), dp(34)).apply { marginStart = dp(6) }
            background = circleBg(VOICE_ACTION_BTN_BG)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            contentDescription = "Finish dictation"
            setOnClickListener { listener?.onVoiceDone() }
        }
        voiceDoneIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_check)
            setColorFilter(KeyboardTheme.ACCENT)
            layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
        }
        voiceDoneSpinner = ProgressBar(context).apply {
            isIndeterminate = true
            visibility = View.GONE
            indeterminateTintList = ColorStateList.valueOf(KeyboardTheme.ACCENT)
            layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
        }
        voiceDoneBtn.addView(voiceDoneIcon)
        voiceDoneBtn.addView(voiceDoneSpinner)
        predBar.addView(voiceDoneBtn)

        addView(predBar)
    }

    fun setToolbarExpanded(expanded: Boolean) {
        toolbarExpanded = expanded
        toolbarRow.visibility = if (expanded) View.VISIBLE else View.GONE
        // ic_chevron_down points DOWN (v) at 0f and UP (^) at 180f:
        // collapsed -> point UP (^) to expand upward; expanded -> point DOWN (v) to collapse downward.
        chevronBtn.rotation = if (expanded) 0f else 180f
    }

    fun setResizeActive(active: Boolean) {
        isResizeActive = active
        resizeBtn.setColorFilter(if (active) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_PRIMARY)
    }

    fun setActivePanel(panel: ActivePanel) {
        activePanel = panel
        clipboardBtn.setColorFilter(if (panel == ActivePanel.CLIPBOARD) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_PRIMARY)
        emojiBtn.setColorFilter(if (panel == ActivePanel.EMOJI) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_PRIMARY)
        cursorBtn.setColorFilter(if (panel == ActivePanel.CURSOR_EDIT) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_PRIMARY)
        resizeBtn.setColorFilter(if (isResizeActive) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_PRIMARY)
        settingsBtn.setColorFilter(KeyboardTheme.TEXT_SECONDARY)
    }

    fun setVoiceActive(active: Boolean) {
        setVoiceState(isRecording = active, isFinalizing = false)
    }

    fun setVoiceState(isRecording: Boolean, isFinalizing: Boolean, statusText: String? = null) {
        isVoiceActive = isRecording || isFinalizing
        this.isVoiceFinalizing = isFinalizing
        voiceWaveform.setVisualizerState(isListening = isRecording, isFinalizing = isFinalizing)

        if (isVoiceActive) {
            // Hide left collapse chevron and idle mic button; show pill + circular × / ✓ controls
            chevronBtn.visibility = View.GONE
            micBtn.visibility = View.GONE
            voiceCancelBtn.visibility = View.VISIBLE
            voiceDoneBtn.visibility = View.VISIBLE
            voiceWaveform.visibility = View.VISIBLE

            if (isFinalizing) {
                voiceDoneIcon.visibility = View.GONE
                voiceDoneSpinner.visibility = View.VISIBLE
                voiceDoneBtn.isClickable = false
                voiceDoneBtn.contentDescription = statusText ?: "Finalizing dictation"
            } else {
                voiceDoneIcon.visibility = View.VISIBLE
                voiceDoneSpinner.visibility = View.GONE
                voiceDoneBtn.isClickable = true
                voiceDoneBtn.contentDescription = "Finish dictation"
            }
        } else {
            // Restore normal toolbar layout (^/v chevron + predictions + top-right mic)
            chevronBtn.visibility = View.VISIBLE
            voiceCancelBtn.visibility = View.GONE
            voiceDoneBtn.visibility = View.GONE
            micBtn.visibility = View.VISIBLE
            micBtn.background = pillBg(KeyboardTheme.ACCENT_SOFT, dp(10).toFloat(), KeyboardTheme.ACCENT_BORDER)
            micIcon.setImageResource(R.drawable.ic_mic)
            micIcon.setColorFilter(KeyboardTheme.ACCENT)
            micIcon.visibility = View.VISIBLE
            micSpinner.visibility = View.GONE
            micBtn.contentDescription = "Start NanoVoice live dictation"
        }
        syncCenterVisibility()
    }

    fun setVoiceStatus(statusText: String) {
        if (isVoiceFinalizing) {
            voiceDoneBtn.contentDescription = statusText
        }
    }

    fun pushVoiceAmplitude(amp: Float) {
        if (isVoiceActive && !isVoiceFinalizing) {
            voiceWaveform.pushAmplitude(amp)
        }
    }

    fun setPredictions(suggestions: PredictionBarSuggestions, enabled: Boolean) {
        currentSuggestions = suggestions
        if (!enabled) {
            slotLeft.text = ""
            slotLeft.background = null
            slotLeft.setTextColor(KeyboardTheme.TEXT_SECONDARY)
            slotCenter.text = ""
            slotRight.text = ""
            slotCenter.background = null
            slotCenter.setTextColor(KeyboardTheme.TEXT_PRIMARY)
            slotEmoji.text = ""
            slotEmoji.visibility = View.GONE
            return
        }

        if (suggestions.isLeftRevertChip && suggestions.revertOriginalWord.isNotEmpty()) {
            slotLeft.text = "\u201C${suggestions.revertOriginalWord}\u201D"
            slotLeft.background = pillBg(KeyboardTheme.KEY_BG, dp(8).toFloat(), KeyboardTheme.ACCENT_BORDER)
            slotLeft.setTextColor(KeyboardTheme.TEXT_PRIMARY)
            slotLeft.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        } else {
            slotLeft.text = suggestions.left
            slotLeft.background = null
            slotLeft.setTextColor(KeyboardTheme.TEXT_SECONDARY)
            slotLeft.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        slotCenter.text = suggestions.center
        slotRight.text = suggestions.right

        if (suggestions.emojiSuggestion.isNotEmpty()) {
            slotEmoji.text = suggestions.emojiSuggestion
            slotEmoji.visibility = View.VISIBLE
        } else {
            slotEmoji.text = ""
            slotEmoji.visibility = View.GONE
        }

        // Crisp SwiftKey visual cue whenever Space will auto-replace the composing word!
        if (suggestions.autoApplyCenter && suggestions.center.isNotEmpty()) {
            slotCenter.background = pillBg(KeyboardTheme.ACCENT_SOFT, dp(8).toFloat(), KeyboardTheme.ACCENT_BORDER)
            slotCenter.setTextColor(KeyboardTheme.ACCENT)
        } else {
            slotCenter.background = null
            slotCenter.setTextColor(KeyboardTheme.TEXT_PRIMARY)
        }
    }

    fun setQuickClipboardText(text: String?, isSensitive: Boolean = false) {
        quickClipboardImageEntry = null
        quickClipboardText = text
        quickClipboardIsSensitive = isSensitive && !text.isNullOrEmpty()
        if (!text.isNullOrEmpty()) {
            quickClipRow.gravity = Gravity.CENTER
            quickClipPill.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(30))
            quickClipPill.setPadding(dp(10), 0, dp(3), 0)
            quickClipLabel.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            quickClipThumb.visibility = View.GONE
            if (isSensitive) {
                quickClipLabel.typeface = Typeface.DEFAULT_BOLD
                quickClipLabel.text = "Paste ••••"
            } else {
                quickClipLabel.typeface = Typeface.DEFAULT
                val singleLine = text.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim()
                quickClipLabel.text = "Paste: $singleLine"
            }
            quickClipPill.requestLayout()
        }
        syncCenterVisibility()
    }

    fun setQuickClipboardImage(entry: ClipboardEntry, thumbnail: Bitmap?) {
        quickClipboardText = null
        quickClipboardIsSensitive = false
        quickClipboardImageEntry = entry
        quickClipRow.gravity = Gravity.CENTER
        quickClipPill.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(30))
        quickClipPill.setPadding(if (thumbnail != null) dp(5) else dp(10), 0, dp(3), 0)
        quickClipLabel.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        quickClipLabel.typeface = Typeface.DEFAULT_BOLD
        if (thumbnail != null) {
            quickClipThumb.setImageBitmap(thumbnail)
            quickClipThumb.visibility = View.VISIBLE
        } else {
            quickClipThumb.visibility = View.GONE
        }
        quickClipLabel.text = "Paste"
        quickClipPill.requestLayout()
        syncCenterVisibility()
    }

    fun clearQuickClipboard() {
        quickClipboardText = null
        quickClipboardIsSensitive = false
        quickClipboardImageEntry = null
        syncCenterVisibility()
    }

    fun clearInlineAutofillViews() {
        inlineChipHost.removeAllViews()
        inlineScrollView.scrollTo(0, 0)
        hasInlineAutofill = false
        syncCenterVisibility()
    }

    /**
     * Adds an inflated Android 11+ [InlineContentView] chip while preserving the exact pixel
     * width & height set by `InlineSuggestion.inflate()` on `view.layoutParams`.
     *
     * Note: `InlineContentView` does NOT override `onMeasure()`, so replacing its exact
     * `layoutParams` with `(WRAP_CONTENT, WRAP_CONTENT)` inside a `HorizontalScrollView`
     * (which measures with `MeasureSpec.UNSPECIFIED`) causes `measuredWidth == 0` and
     * renders invisible chips!
     */
    fun addInlineAutofillView(view: View, index: Int = -1) {
        val existingLp = view.layoutParams
        val chipWidth = if (existingLp != null && existingLp.width > 0) {
            existingLp.width
        } else {
            LayoutParams.WRAP_CONTENT
        }
        val chipHeight = if (existingLp != null && existingLp.height > 0) {
            existingLp.height
        } else {
            dp(36)
        }
        view.minimumWidth = dp(40)
        view.minimumHeight = dp(32)
        view.layoutParams = LayoutParams(chipWidth, chipHeight).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginEnd = dp(6)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && view is InlineContentView) {
            view.setZOrderedOnTop(true)
        }
        val insertIndex = if (index in 0..inlineChipHost.childCount) index else inlineChipHost.childCount
        inlineChipHost.addView(view, insertIndex)
        hasInlineAutofill = true
        syncCenterVisibility()
        inlineChipHost.requestLayout()
        inlineClipContainer.invalidate()
    }

    fun showTransientFeedback(message: String) {
        handler.removeCallbacks(clearFeedbackRunnable)
        feedbackBanner.text = message
        feedbackBanner.visibility = View.VISIBLE
        voiceBarRow.visibility = View.GONE
        suggestionsRow.visibility = View.GONE
        quickClipRow.visibility = View.GONE
        inlineAutofillRow.visibility = View.GONE
        handler.postDelayed(clearFeedbackRunnable, 1800L)
    }

    private fun syncCenterVisibility() {
        if (feedbackBanner.visibility == View.VISIBLE) return
        val hasQuickClip = !quickClipboardText.isNullOrEmpty() || quickClipboardImageEntry != null
        when {
            isVoiceActive -> {
                voiceBarRow.visibility = View.VISIBLE
                inlineAutofillRow.visibility = View.GONE
                quickClipRow.visibility = View.GONE
                suggestionsRow.visibility = View.GONE
            }
            hasInlineAutofill -> {
                voiceBarRow.visibility = View.GONE
                inlineAutofillRow.visibility = View.VISIBLE
                quickClipRow.visibility = View.GONE
                suggestionsRow.visibility = View.GONE
            }
            hasQuickClip -> {
                voiceBarRow.visibility = View.GONE
                inlineAutofillRow.visibility = View.GONE
                quickClipRow.visibility = View.VISIBLE
                suggestionsRow.visibility = View.GONE
            }
            else -> {
                voiceBarRow.visibility = View.GONE
                inlineAutofillRow.visibility = View.GONE
                quickClipRow.visibility = View.GONE
                suggestionsRow.visibility = View.VISIBLE
            }
        }
    }

    private fun toggleOrSelectPanel(target: ActivePanel) {
        val next = if (activePanel == target) ActivePanel.KEYBOARD else target
        listener?.onSelectPanel(next)
    }

    private fun createToolbarIcon(iconRes: Int, description: String, onClick: () -> Unit): ImageButton =
        ImageButton(context).apply {
            setImageResource(iconRes)
            contentDescription = description
            setColorFilter(KeyboardTheme.TEXT_PRIMARY)
            background = null
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener { onClick() }
        }

    private fun createSuggestionSlot(isCenter: Boolean, slotIndex: Int): TextView =
        TextView(context).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6), dp(4), dp(6), dp(4))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCenter) 15.5f else 14.5f)
            setTextColor(if (isCenter) KeyboardTheme.TEXT_PRIMARY else KeyboardTheme.TEXT_SECONDARY)
            typeface = Typeface.create(
                Typeface.SANS_SERIF,
                if (isCenter) Typeface.BOLD else Typeface.NORMAL
            )
            layoutParams = LayoutParams(0, dp(34), 1f)
            setOnClickListener {
                val word = if (slotIndex == 0 &&
                    currentSuggestions.isLeftRevertChip &&
                    currentSuggestions.revertOriginalWord.isNotEmpty()
                ) {
                    currentSuggestions.revertOriginalWord
                } else {
                    text?.toString().orEmpty()
                }
                if (word.isNotEmpty()) {
                    listener?.onSuggestionTap(slotIndex, word)
                }
            }
            setOnLongClickListener {
                val word = if (slotIndex == 0 &&
                    currentSuggestions.isLeftRevertChip &&
                    currentSuggestions.revertOriginalWord.isNotEmpty()
                ) {
                    currentSuggestions.revertOriginalWord
                } else {
                    text?.toString().orEmpty()
                }
                if (word.isNotEmpty()) {
                    listener?.onSuggestionLongPress(word)
                    true
                } else {
                    false
                }
            }
        }

    private fun createVerticalDivider(): View = View(context).apply {
        setBackgroundColor(KeyboardTheme.DIVIDER)
        layoutParams = LayoutParams(dp(1), dp(18))
    }

    private fun pillBg(fillColor: Int, radiusPx: Float, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
            if (strokeColor != 0) {
                setStroke(dp(1), strokeColor)
            }
        }

    private fun circleBg(fillColor: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    /**
     * Compact `WRAP_CONTENT` horizontal pill that caps [quickClipLabel.maxWidth] to the parent's
     * available width minus fixed thumbnail, padding, and inner dismiss-button widths. This keeps
     * short text/screenshot pills tightly wrapped with zero empty dark space while ensuring long
     * text ellipsizes cleanly without ever clipping or pushing out the inner `×` button.
     */
    private inner class QuickClipPillLayout(context: Context) : LinearLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                val maxPillWidth = MeasureSpec.getSize(widthMeasureSpec)
                var fixedWidth = paddingLeft + paddingRight
                if (quickClipThumb.visibility != View.GONE) {
                    val lp = quickClipThumb.layoutParams as MarginLayoutParams
                    fixedWidth += lp.width.coerceAtLeast(0) + lp.marginStart + lp.marginEnd
                }
                if (dismissClipBtn.visibility != View.GONE) {
                    val lp = dismissClipBtn.layoutParams as MarginLayoutParams
                    fixedWidth += lp.width.coerceAtLeast(0) + lp.marginStart + lp.marginEnd
                }
                val labelLp = quickClipLabel.layoutParams as MarginLayoutParams
                fixedWidth += labelLp.marginStart + labelLp.marginEnd
                val maxLabelWidth = (maxPillWidth - fixedWidth).coerceAtLeast(dp(24))
                if (quickClipLabel.maxWidth != maxLabelWidth) {
                    quickClipLabel.maxWidth = maxLabelWidth
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    /**
     * Clips descendant [InlineContentView] remote surfaces strictly to this container's viewport
     * bounds during layout, draw, and horizontal scrolling so out-of-process autofill chips
     * remain visible & tappable on top of the IME window without bleeding over adjacent buttons.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private class InlineContentClipContainer(context: Context) : FrameLayout(context) {
        private val parentBounds = Rect()
        private val contentBounds = Rect()

        private val onDrawListener = ViewTreeObserver.OnDrawListener {
            clipDescendantInlineContentViews()
        }

        private val onScrollChangedListener = ViewTreeObserver.OnScrollChangedListener {
            clipDescendantInlineContentViews()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            viewTreeObserver.addOnDrawListener(onDrawListener)
            viewTreeObserver.addOnScrollChangedListener(onScrollChangedListener)
        }

        override fun onDetachedFromWindow() {
            viewTreeObserver.removeOnDrawListener(onDrawListener)
            viewTreeObserver.removeOnScrollChangedListener(onScrollChangedListener)
            super.onDetachedFromWindow()
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            clipDescendantInlineContentViews()
        }

        private fun clipDescendantInlineContentViews() {
            if (width <= 0 || height <= 0) return
            parentBounds.set(0, 0, width, height)
            clipRecursive(this)
        }

        private fun clipRecursive(view: View) {
            if (view is InlineContentView) {
                contentBounds.set(parentBounds)
                offsetRectIntoDescendantCoords(view, contentBounds)
                view.clipBounds = contentBounds
                return
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    clipRecursive(view.getChildAt(i))
                }
            }
        }
    }

    companion object {
        private const val VOICE_PILL_BG = 0xFF18191B.toInt()
        private const val VOICE_PILL_BORDER = 0xFF262626.toInt()
        private const val VOICE_ACTION_BTN_BG = 0xFF2A2C2E.toInt()
        private const val VOICE_CANCEL_ICON_COLOR = 0xFFF2F2F2.toInt()
    }
}
