package com.nanovoice.app.ime.panels

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.nanovoice.app.R
import com.nanovoice.app.ime.KeyboardTheme

/**
 * Compact Emoji Search bar rendered directly above [com.nanovoice.app.ime.SwiftKeyKeyboardView]
 * while Emoji Search is active. Keystrokes edit an internal query buffer (never touching the
 * host app's InputConnection) and live-filter matching emojis into a scrollable 1-tap strip.
 */
class EmojiSearchBarView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onEmojiPicked(emoji: String)
        fun onClearQuery()
        fun onBackToEmojiGrid()
        fun onCloseSearch()
    }

    var listener: Listener? = null

    private val queryTextView: TextView
    private val clearBtn: ImageButton
    private val resultsScroll: HorizontalScrollView
    private val resultsHost: LinearLayout
    private val emptyHint: TextView

    private var currentResults: List<String> = emptyList()

    init {
        orientation = VERTICAL
        setBackgroundColor(KeyboardTheme.TOP_BAR_BG)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

        // Row 1: [<- Back to grid]  [Search query pill]  [X Clear / Close]
        val inputRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(5), dp(6), dp(3))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(42))
        }

        val backBtn = TextView(context).apply {
            text = "←"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(KeyboardTheme.TEXT_PRIMARY)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            background = pillBg(KeyboardTheme.KEY_MOD_BG, dp(10).toFloat())
            contentDescription = "Back to emoji grid"
            layoutParams = LayoutParams(dp(36), dp(32)).apply { marginEnd = dp(6) }
            setOnClickListener { listener?.onBackToEmojiGrid() }
        }
        inputRow.addView(backBtn)

        val queryPill = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(8), dp(4))
            background = pillBg(KeyboardTheme.KEY_BG, dp(14).toFloat(), KeyboardTheme.ACCENT_BORDER)
            layoutParams = LayoutParams(0, dp(32), 1f)
        }

        val searchIcon = TextView(context).apply {
            text = "🔍"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
        }
        queryPill.addView(searchIcon)

        queryTextView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(KeyboardTheme.TEXT_SECONDARY)
            text = "Search emojis…"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        queryPill.addView(queryTextView)

        clearBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_close)
            contentDescription = "Clear search"
            setColorFilter(KeyboardTheme.TEXT_SECONDARY)
            background = null
            layoutParams = LayoutParams(dp(26), dp(26))
            setOnClickListener { listener?.onClearQuery() }
        }
        queryPill.addView(clearBtn)
        inputRow.addView(queryPill)

        val doneBtn = TextView(context).apply {
            text = "ABC"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(KeyboardTheme.ACCENT)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            background = pillBg(KeyboardTheme.ACCENT_SOFT, dp(10).toFloat(), KeyboardTheme.ACCENT_BORDER)
            contentDescription = "Close emoji search"
            layoutParams = LayoutParams(dp(44), dp(32)).apply { marginStart = dp(6) }
            setOnClickListener { listener?.onCloseSearch() }
        }
        inputRow.addView(doneBtn)
        addView(inputRow)

        // Row 2: Live horizontally scrollable matching emojis strip
        val stripFrame = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(46))
        }

        resultsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        resultsHost = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(2), dp(6), dp(4))
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
        }
        resultsScroll.addView(resultsHost)
        stripFrame.addView(resultsScroll)

        emptyHint = TextView(context).apply {
            text = "No matching emojis"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(KeyboardTheme.TEXT_MUTED)
            visibility = View.GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        stripFrame.addView(emptyHint)
        addView(stripFrame)

        val divider = View(context).apply {
            setBackgroundColor(KeyboardTheme.DIVIDER)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 1)
        }
        addView(divider)
    }

    fun firstMatchingEmoji(): String? = currentResults.firstOrNull()

    fun render(query: String, recentEmojis: List<String>) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            queryTextView.text = "Search emojis…"
            queryTextView.setTextColor(KeyboardTheme.TEXT_SECONDARY)
            val defaults = ArrayList<String>(24)
            for (r in recentEmojis) {
                if (defaults.none { it == r }) defaults.add(r)
                if (defaults.size >= 12) break
            }
            for (p in EmojiCatalog.popularEmojis) {
                if (defaults.none { it == p }) defaults.add(p)
                if (defaults.size >= 24) break
            }
            bindResults(defaults)
        } else {
            queryTextView.text = "$query|"
            queryTextView.setTextColor(KeyboardTheme.TEXT_PRIMARY)
            val matches = EmojiCatalog.search(trimmed, limit = 36)
            bindResults(matches)
        }
    }

    private fun bindResults(emojis: List<String>) {
        currentResults = emojis
        resultsHost.removeAllViews()
        if (emojis.isEmpty()) {
            resultsScroll.visibility = View.GONE
            emptyHint.visibility = View.VISIBLE
            return
        }
        emptyHint.visibility = View.GONE
        resultsScroll.visibility = View.VISIBLE
        resultsScroll.scrollTo(0, 0)

        for (emoji in emojis) {
            val chip = TextView(context).apply {
                text = emoji
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                background = pillBg(KeyboardTheme.KEY_BG, dp(10).toFloat())
                layoutParams = LayoutParams(dp(42), dp(38)).apply {
                    marginEnd = dp(5)
                }
                setOnClickListener { listener?.onEmojiPicked(emoji) }
            }
            resultsHost.addView(chip)
        }
    }

    private fun pillBg(fill: Int, radiusPx: Float, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            if (stroke != 0) {
                setStroke(dp(1), stroke)
            }
        }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
