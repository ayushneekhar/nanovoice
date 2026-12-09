package com.nanovoice.app.ime.panels

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.nanovoice.app.R
import com.nanovoice.app.ime.KeyboardTheme
import com.nanovoice.app.keyboard.clipboard.ClipboardEntry

/**
 * Inline SwiftKey-style Clipboard History panel:
 * - Auto-captured clips + pinned clips at top
 * - 1-tap card to paste straight into active InputConnection
 * - Pin/Unpin and Delete buttons per clip, plus Clear Unpinned button
 */
class ClipboardPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onPasteClip(text: String)
        fun onTogglePin(id: String)
        fun onDeleteClip(id: String)
        fun onClearUnpinned()
        fun onBackToKeyboard()
    }

    var listener: Listener? = null

    private val listContainer: LinearLayout
    private val emptyLabel: TextView
    private val clearBtn: TextView

    init {
        orientation = VERTICAL
        setBackgroundColor(KeyboardTheme.BG)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(258))

        // Header bar
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(10), dp(8))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        val title = TextView(context).apply {
            text = "Clipboard"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(KeyboardTheme.TEXT_PRIMARY)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(title)

        clearBtn = TextView(context).apply {
            text = "Clear"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(KeyboardTheme.TEXT_SECONDARY)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = roundedBg(KeyboardTheme.KEY_MOD_BG, dp(8).toFloat())
            setOnClickListener { listener?.onClearUnpinned() }
        }
        header.addView(clearBtn)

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
            text = "Copied text will automatically appear here.\nPin frequent snippets to keep them forever."
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(KeyboardTheme.TEXT_SECONDARY)
            setPadding(dp(24), dp(48), dp(24), dp(24))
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
    }

    fun render(entries: List<ClipboardEntry>) {
        listContainer.removeAllViews()
        if (entries.isEmpty()) {
            listContainer.addView(emptyLabel)
            clearBtn.visibility = View.GONE
            return
        }
        clearBtn.visibility = if (entries.any { !it.pinned }) View.VISIBLE else View.GONE

        for (entry in entries) {
            listContainer.addView(buildCard(entry))
        }
    }

    private fun buildCard(entry: ClipboardEntry): View {
        val card = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(6), dp(10))
            background = roundedBg(
                fill = if (entry.pinned) KeyboardTheme.PANEL_CARD_PINNED_BG else KeyboardTheme.PANEL_CARD_BG,
                radiusPx = dp(10).toFloat(),
                stroke = if (entry.pinned) KeyboardTheme.ACCENT_BORDER else KeyboardTheme.PANEL_CARD_BORDER
            )
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(7)
            }
            setOnClickListener { listener?.onPasteClip(entry.text) }
        }

        val textView = TextView(context).apply {
            text = entry.text
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(KeyboardTheme.TEXT_PRIMARY)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        card.addView(textView)

        val pinBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_pin)
            contentDescription = if (entry.pinned) "Unpin clip" else "Pin clip"
            setColorFilter(if (entry.pinned) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_MUTED)
            background = null
            layoutParams = LayoutParams(dp(34), dp(34))
            setOnClickListener { listener?.onTogglePin(entry.id) }
        }
        card.addView(pinBtn)

        val delBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_delete)
            contentDescription = "Delete clip"
            setColorFilter(KeyboardTheme.TEXT_MUTED)
            background = null
            layoutParams = LayoutParams(dp(34), dp(34))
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
