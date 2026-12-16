package com.nanovoice.app.ime.panels

import android.content.Context
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nanovoice.app.R
import com.nanovoice.app.ime.KeyboardTheme
import com.nanovoice.app.keyboard.clipboard.ClipboardEntry
import com.nanovoice.app.keyboard.clipboard.ScreenshotClipboardObserver
import com.nanovoice.app.keyboard.snippets.SnippetEngine
import com.nanovoice.app.keyboard.snippets.SnippetEntry
import java.io.File

/**
 * Inline SwiftKey/Samsung-style Clipboard History & Quick Snippets panel supporting:
 * - Clipboard tab: unified text clips + image/screenshot thumbnails with 1-tap paste, Pin/Unpin,
 *   Delete, and Clear Unpinned.
 * - Snippets tab: 1-tap insertion of prefix-triggered text snippets (with live `{date}` / `{time}`
 *   expansion) plus direct `+ Manage` shortcut into NanoVoice's Snippets editor.
 */
class ClipboardPanelView(context: Context) : LinearLayout(context) {

    enum class Tab {
        CLIPBOARD,
        SNIPPETS
    }

    interface Listener {
        fun onPasteTextClip(text: String)
        fun onPasteImageClip(entry: ClipboardEntry)
        fun onTogglePin(id: String)
        fun onDeleteClip(id: String)
        fun onClearUnpinned()
        fun onPasteSnippet(entry: SnippetEntry)
        fun onOpenSnippetsManager()
        fun onBackToKeyboard()
    }

    var listener: Listener? = null

    private var activeTab = Tab.CLIPBOARD
    private var lastClipboardEntries: List<ClipboardEntry> = emptyList()
    private var lastSnippets: List<SnippetEntry> = emptyList()
    private var lastResolveFile: (ClipboardEntry) -> File? = { null }

    private val clipboardTabBtn: TextView
    private val snippetsTabBtn: TextView
    private val listContainer: LinearLayout
    private val emptyLabel: TextView
    private val clearBtn: TextView
    private val manageSnippetsBtn: TextView

    init {
        orientation = VERTICAL
        setBackgroundColor(KeyboardTheme.BG)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(236))

        // Header bar with 2-tab pill switcher (Clipboard | Snippets)
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(10), dp(8))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        val tabGroup = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(2))
            background = roundedBg(KeyboardTheme.KEY_MOD_BG, dp(9).toFloat(), KeyboardTheme.DIVIDER)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }

        clipboardTabBtn = TextView(context).apply {
            text = "Clipboard"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener {
                if (activeTab != Tab.CLIPBOARD) {
                    activeTab = Tab.CLIPBOARD
                    syncTabStyles()
                    renderCurrentTab()
                }
            }
        }
        snippetsTabBtn = TextView(context).apply {
            text = "Snippets"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener {
                if (activeTab != Tab.SNIPPETS) {
                    activeTab = Tab.SNIPPETS
                    syncTabStyles()
                    renderCurrentTab()
                }
            }
        }
        tabGroup.addView(clipboardTabBtn)
        tabGroup.addView(snippetsTabBtn)
        header.addView(tabGroup)

        val spacer = View(context).apply {
            layoutParams = LayoutParams(0, 1, 1f)
        }
        header.addView(spacer)

        clearBtn = TextView(context).apply {
            text = "Clear"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(KeyboardTheme.TEXT_SECONDARY)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = roundedBg(KeyboardTheme.KEY_MOD_BG, dp(8).toFloat())
            setOnClickListener { listener?.onClearUnpinned() }
        }
        header.addView(clearBtn)

        manageSnippetsBtn = TextView(context).apply {
            text = "+ Manage"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(KeyboardTheme.ACCENT)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = roundedBg(KeyboardTheme.KEY_MOD_BG, dp(8).toFloat(), KeyboardTheme.ACCENT_BORDER)
            visibility = View.GONE
            setOnClickListener { listener?.onOpenSnippetsManager() }
        }
        header.addView(manageSnippetsBtn)

        val backBtn = TextView(context).apply {
            text = "ABC"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(KeyboardTheme.ACCENT)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = roundedBg(KeyboardTheme.ACCENT_SOFT, dp(8).toFloat())
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            }
            setOnClickListener { listener?.onBackToKeyboard() }
        }
        header.addView(backBtn)
        addView(header)

        emptyLabel = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(KeyboardTheme.TEXT_SECONDARY)
            setPadding(dp(24), dp(36), dp(24), dp(24))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        val scroll = ScrollView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        listContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(10), dp(2), dp(10), dp(10))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        scroll.addView(listContainer)
        addView(scroll)

        syncTabStyles()
    }

    fun setPanelHeightPx(heightPx: Int) {
        val lp = layoutParams ?: LayoutParams(LayoutParams.MATCH_PARENT, heightPx)
        if (lp.height != heightPx) {
            lp.height = heightPx
            layoutParams = lp
        }
    }

    fun setActiveTab(tab: Tab) {
        if (activeTab != tab) {
            activeTab = tab
            syncTabStyles()
            renderCurrentTab()
        }
    }

    fun render(
        entries: List<ClipboardEntry>,
        snippets: List<SnippetEntry> = lastSnippets,
        resolveFile: (ClipboardEntry) -> File?
    ) {
        lastClipboardEntries = entries
        lastSnippets = snippets
        lastResolveFile = resolveFile
        renderCurrentTab()
    }

    private fun syncTabStyles() {
        val clipActive = activeTab == Tab.CLIPBOARD
        clipboardTabBtn.background = if (clipActive) {
            roundedBg(KeyboardTheme.ACCENT_SOFT, dp(7).toFloat(), KeyboardTheme.ACCENT_BORDER)
        } else {
            null
        }
        clipboardTabBtn.setTextColor(if (clipActive) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_SECONDARY)

        snippetsTabBtn.background = if (!clipActive) {
            roundedBg(KeyboardTheme.ACCENT_SOFT, dp(7).toFloat(), KeyboardTheme.ACCENT_BORDER)
        } else {
            null
        }
        snippetsTabBtn.setTextColor(if (!clipActive) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_SECONDARY)
    }

    private fun renderCurrentTab() {
        listContainer.removeAllViews()
        if (activeTab == Tab.CLIPBOARD) {
            manageSnippetsBtn.visibility = View.GONE
            if (lastClipboardEntries.isEmpty()) {
                emptyLabel.text = "Copied text and new screenshots automatically appear here.\nPin frequent snippets to keep them forever."
                listContainer.addView(emptyLabel)
                clearBtn.visibility = View.GONE
                return
            }
            clearBtn.visibility = if (lastClipboardEntries.any { !it.pinned }) View.VISIBLE else View.GONE
            for (entry in lastClipboardEntries) {
                listContainer.addView(buildClipboardCard(entry, lastResolveFile))
            }
        } else {
            clearBtn.visibility = View.GONE
            manageSnippetsBtn.visibility = View.VISIBLE
            if (lastSnippets.isEmpty()) {
                emptyLabel.text = "No text snippets yet.\nTap + Manage to add shortcuts like ;em, ;upi, or ;addr with {date} and {time}."
                listContainer.addView(emptyLabel)
                return
            }
            val nowMs = System.currentTimeMillis()
            for (snippet in lastSnippets) {
                listContainer.addView(buildSnippetCard(snippet, nowMs))
            }
        }
    }

    private fun buildSnippetCard(snippet: SnippetEntry, nowMs: Long): View {
        val card = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = roundedBg(
                fill = KeyboardTheme.PANEL_CARD_BG,
                radiusPx = dp(10).toFloat(),
                stroke = KeyboardTheme.PANEL_CARD_BORDER
            )
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(7)
            }
            setOnClickListener {
                listener?.onPasteSnippet(snippet)
            }
        }

        val triggerBadge = TextView(context).apply {
            text = snippet.trigger
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(KeyboardTheme.ACCENT)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = roundedBg(KeyboardTheme.ACCENT_SOFT, dp(7).toFloat(), KeyboardTheme.ACCENT_BORDER)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(10)
            }
        }
        card.addView(triggerBadge)

        val expandedPreview = SnippetEngine.expandTemplate(snippet.expansion, nowMs = nowMs)
        val previewView = TextView(context).apply {
            text = expandedPreview
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(KeyboardTheme.TEXT_PRIMARY)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        card.addView(previewView)
        return card
    }

    private fun buildClipboardCard(entry: ClipboardEntry, resolveFile: (ClipboardEntry) -> File?): View {
        val isImg = entry.isImage()
        val card = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (isImg) {
                setPadding(dp(8), dp(5), dp(4), dp(5))
            } else {
                setPadding(dp(10), dp(8), dp(6), dp(8))
            }
            background = roundedBg(
                fill = if (entry.pinned) KeyboardTheme.PANEL_CARD_PINNED_BG else KeyboardTheme.PANEL_CARD_BG,
                radiusPx = dp(10).toFloat(),
                stroke = if (entry.pinned) KeyboardTheme.ACCENT_BORDER else KeyboardTheme.PANEL_CARD_BORDER
            )
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = if (isImg) dp(5) else dp(7)
            }
            setOnClickListener {
                if (isImg) {
                    listener?.onPasteImageClip(entry)
                } else {
                    listener?.onPasteTextClip(entry.text)
                }
            }
        }

        if (isImg) {
            val file = resolveFile(entry)
            val thumb = file?.let { ScreenshotClipboardObserver.decodeThumbnail(it, dp(48)) }
            val imgView = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(KeyboardTheme.KEY_MOD_BG)
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, dp(6).toFloat())
                    }
                }
                layoutParams = LayoutParams(dp(44), dp(34)).apply {
                    marginEnd = dp(8)
                }
                if (thumb != null) setImageBitmap(thumb)
            }
            card.addView(imgView)

            val pasteLabel = TextView(context).apply {
                text = "Paste"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(KeyboardTheme.ACCENT)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            card.addView(pasteLabel)
        } else {
            val textView = TextView(context).apply {
                text = entry.text
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTextColor(KeyboardTheme.TEXT_PRIMARY)
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            card.addView(textView)
        }

        val actionSize = if (isImg) dp(30) else dp(34)
        val pinBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_pin)
            contentDescription = if (entry.pinned) "Unpin clip" else "Pin clip"
            setColorFilter(if (entry.pinned) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_MUTED)
            background = null
            layoutParams = LayoutParams(actionSize, actionSize)
            setOnClickListener { listener?.onTogglePin(entry.id) }
        }
        card.addView(pinBtn)

        val delBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_delete)
            contentDescription = "Delete clip"
            setColorFilter(KeyboardTheme.TEXT_MUTED)
            background = null
            layoutParams = LayoutParams(actionSize, actionSize)
            setOnClickListener { listener?.onDeleteClip(entry.id) }
        }
        card.addView(delBtn)

        return card
    }

    private fun roundedBg(fill: Int, radiusPx: Float, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            if (stroke != 0) setStroke(dp(1), stroke)
        }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
