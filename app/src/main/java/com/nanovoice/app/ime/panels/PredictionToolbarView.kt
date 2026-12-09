package com.nanovoice.app.ime.panels

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.nanovoice.app.R
import com.nanovoice.app.ime.KeyboardTheme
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
 * 1. Collapsible clean Toolbar (Clipboard · Emoji · Cursor/Text Edit · Settings) — zero bloat.
 * 2. Always-visible Prediction Strip:
 *    [v toolbar toggle] | [Left | Center (bold) | Right] OR [Inline Autofill chips] | [Pinned Top-Right Mic]
 *
 * Supports:
 * - Long-press on any prediction chip to forget/remove a learned word
 * - Native Android Inline Autofill (Bitwarden / Passkeys / SMS OTPs) chips seamlessly replacing
 *   the center suggestion strip while active
 * - 1-tap recent clipboard suggestion chip
 */
class PredictionToolbarView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onToggleToolbarExpanded(expanded: Boolean)
        fun onSelectPanel(panel: ActivePanel)
        fun onOpenSettings()
        fun onMicTap()
        fun onSuggestionTap(slotIndex: Int, word: String)
        fun onSuggestionLongPress(word: String)
        fun onQuickClipboardPaste(text: String)
        fun onDismissInlineAutofill()
    }

    var listener: Listener? = null

    private val handler = Handler(Looper.getMainLooper())
    private var toolbarExpanded = false
    private var activePanel = ActivePanel.KEYBOARD
    private var isVoiceActive = false
    private var currentSuggestions = PredictionBarSuggestions()
    private var quickClipboardText: String? = null
    private var hasInlineAutofill = false

    // Toolbar row (collapsible)
    private val toolbarRow: LinearLayout
    private val clipboardBtn: ImageButton
    private val emojiBtn: ImageButton
    private val cursorBtn: ImageButton
    private val settingsBtn: ImageButton

    // Prediction strip row (always visible)
    private val chevronBtn: ImageButton
    private val centerContainer: FrameLayout
    private val suggestionsRow: LinearLayout
    private val slotLeft: TextView
    private val slotCenter: TextView
    private val slotRight: TextView

    // Quick clipboard suggestion pill (shown briefly after copying)
    private val quickClipRow: LinearLayout
    private val quickClipChip: TextView

    // Inline Autofill strip (Bitwarden / Passkeys / OTPs)
    private val inlineAutofillRow: LinearLayout
    private val inlineScrollView: HorizontalScrollView
    private val inlineChipHost: LinearLayout

    // Transient feedback banner (e.g. "Forgot 'word'")
    private val feedbackBanner: TextView

    // Pinned top-right NanoVoice Mic button
    private val micBtn: FrameLayout
    private val micIcon: ImageView

    private val clearFeedbackRunnable = Runnable {
        feedbackBanner.visibility = View.GONE
        syncCenterVisibility()
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(KeyboardTheme.TOP_BAR_BG)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

        // --- 1. Expandable Toolbar (Clipboard, Emoji, Cursor/Edit, Settings) ---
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
        settingsBtn = createToolbarIcon(R.drawable.ic_settings, "NanoVoice settings") {
            listener?.onOpenSettings()
        }

        toolbarRow.addView(clipboardBtn)
        toolbarRow.addView(emojiBtn)
        toolbarRow.addView(cursorBtn)
        toolbarRow.addView(settingsBtn)
        addView(toolbarRow)

        // Subtle divider below toolbar when visible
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
            setPadding(dp(4), dp(2), dp(6), dp(2))
        }

        // Left: [v] toolbar toggle
        chevronBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_chevron_down)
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

        // Center area: switches cleanly between 3-slot predictions, quick clipboard chip, inline autofill, or feedback banner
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

        suggestionsRow.addView(slotLeft)
        suggestionsRow.addView(createVerticalDivider())
        suggestionsRow.addView(slotCenter)
        suggestionsRow.addView(createVerticalDivider())
        suggestionsRow.addView(slotRight)
        centerContainer.addView(suggestionsRow)

        // 2b. Quick 1-tap clipboard paste bar
        quickClipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(4), 0, dp(4), 0)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        quickClipChip = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(KeyboardTheme.TEXT_PRIMARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = pillBg(KeyboardTheme.KEY_BG, dp(16).toFloat(), KeyboardTheme.ACCENT_BORDER)
            layoutParams = LayoutParams(0, dp(32), 1f)
            setOnClickListener {
                val clip = quickClipboardText
                if (!clip.isNullOrEmpty()) {
                    quickClipboardText = null
                    syncCenterVisibility()
                    listener?.onQuickClipboardPaste(clip)
                }
            }
        }
        val dismissClipBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_close)
            contentDescription = "Dismiss clipboard suggestion"
            setColorFilter(KeyboardTheme.TEXT_SECONDARY)
            background = null
            layoutParams = LayoutParams(dp(28), dp(28)).apply { marginStart = dp(4) }
            setOnClickListener {
                quickClipboardText = null
                syncCenterVisibility()
            }
        }
        quickClipRow.addView(quickClipChip)
        quickClipRow.addView(dismissClipBtn)
        centerContainer.addView(quickClipRow)

        // 2c. Android Inline Autofill strip (Bitwarden / Passkeys / SMS OTPs)
        inlineAutofillRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        inlineScrollView = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        }
        inlineChipHost = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(4), 0)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        inlineScrollView.addView(inlineChipHost)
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
        inlineAutofillRow.addView(inlineScrollView)
        inlineAutofillRow.addView(dismissInlineBtn)
        centerContainer.addView(inlineAutofillRow)

        // 2d. Transient feedback banner (e.g., "Forgot 'typo'")
        feedbackBanner = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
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

        // Right: Pinned top-right NanoVoice Mic button!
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
        micBtn.addView(micIcon)
        predBar.addView(micBtn)

        addView(predBar)
    }

    fun setToolbarExpanded(expanded: Boolean) {
        toolbarExpanded = expanded
        toolbarRow.visibility = if (expanded) View.VISIBLE else View.GONE
        chevronBtn.rotation = if (expanded) 180f else 0f
    }

    fun setActivePanel(panel: ActivePanel) {
        activePanel = panel
        clipboardBtn.setColorFilter(if (panel == ActivePanel.CLIPBOARD) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_PRIMARY)
        emojiBtn.setColorFilter(if (panel == ActivePanel.EMOJI) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_PRIMARY)
        cursorBtn.setColorFilter(if (panel == ActivePanel.CURSOR_EDIT) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_PRIMARY)
        settingsBtn.setColorFilter(KeyboardTheme.TEXT_SECONDARY)
    }

    fun setVoiceActive(active: Boolean) {
        isVoiceActive = active
        if (active) {
            micBtn.background = pillBg(KeyboardTheme.RECORDING_RED, dp(10).toFloat())
            micIcon.setImageResource(R.drawable.ic_stop)
            micIcon.setColorFilter(0xFF000000.toInt())
            micBtn.contentDescription = "Stop dictation"
        } else {
            micBtn.background = pillBg(KeyboardTheme.ACCENT_SOFT, dp(10).toFloat(), KeyboardTheme.ACCENT_BORDER)
            micIcon.setImageResource(R.drawable.ic_mic)
            micIcon.setColorFilter(KeyboardTheme.ACCENT)
            micBtn.contentDescription = "Start NanoVoice live dictation"
        }
    }

    fun setPredictions(suggestions: PredictionBarSuggestions, enabled: Boolean) {
        currentSuggestions = suggestions
        if (!enabled) {
            slotLeft.text = ""
            slotCenter.text = ""
            slotRight.text = ""
            slotCenter.background = null
            return
        }
        slotLeft.text = suggestions.left
        slotCenter.text = suggestions.center
        slotRight.text = suggestions.right

        // Subtle pill highlight on center slot when autocorrect will auto-apply it on Space
        slotCenter.background = if (suggestions.autoApplyCenter && suggestions.center.isNotEmpty()) {
            pillBg(KeyboardTheme.KEY_MOD_BG, dp(8).toFloat())
        } else {
            null
        }
    }

    fun setQuickClipboardText(text: String?) {
        quickClipboardText = text
        if (!text.isNullOrEmpty()) {
            val singleLine = text.replace('\n', ' ').trim()
            quickClipChip.text = "Paste: $singleLine"
        }
        syncCenterVisibility()
    }

    fun clearInlineAutofillViews() {
        inlineChipHost.removeAllViews()
        hasInlineAutofill = false
        syncCenterVisibility()
    }

    fun addInlineAutofillView(view: View) {
        val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginEnd = dp(6)
        }
        view.layoutParams = lp
        inlineChipHost.addView(view)
        hasInlineAutofill = true
        syncCenterVisibility()
    }

    fun showTransientFeedback(message: String) {
        handler.removeCallbacks(clearFeedbackRunnable)
        feedbackBanner.text = message
        feedbackBanner.visibility = View.VISIBLE
        suggestionsRow.visibility = View.GONE
        quickClipRow.visibility = View.GONE
        inlineAutofillRow.visibility = View.GONE
        handler.postDelayed(clearFeedbackRunnable, 1600L)
    }

    private fun syncCenterVisibility() {
        if (feedbackBanner.visibility == View.VISIBLE) return
        when {
            hasInlineAutofill -> {
                inlineAutofillRow.visibility = View.VISIBLE
                quickClipRow.visibility = View.GONE
                suggestionsRow.visibility = View.GONE
            }
            !quickClipboardText.isNullOrEmpty() -> {
                inlineAutofillRow.visibility = View.GONE
                quickClipRow.visibility = View.VISIBLE
                suggestionsRow.visibility = View.GONE
            }
            else -> {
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
                val word = text?.toString().orEmpty()
                if (word.isNotEmpty()) {
                    listener?.onSuggestionTap(slotIndex, word)
                }
            }
            setOnLongClickListener {
                val word = text?.toString().orEmpty()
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

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
}
