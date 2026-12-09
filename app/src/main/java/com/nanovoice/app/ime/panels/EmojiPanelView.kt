package com.nanovoice.app.ime.panels

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.nanovoice.app.R
import com.nanovoice.app.ime.KeyboardTheme

/**
 * Fast categorized Emoji Picker panel with persisted Recents + ABC / Backspace footer.
 */
class EmojiPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onEmojiSelected(emoji: String)
        fun onBackspaceTap()
        fun onBackToKeyboard()
        fun onOpenSearch()
    }

    var listener: Listener? = null

    private val prefs = context.getSharedPreferences("nanovoice_emoji", Context.MODE_PRIVATE)
    private val recents = ArrayList<String>()
    private val handler = Handler(Looper.getMainLooper())

    private var selectedTab = 1 // Default to Smileys unless recents populated
    private val tabViews = ArrayList<TextView>()
    private var currentEmojis: List<String> = emptyList()

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = currentEmojis.size
        override fun getItem(position: Int): String = currentEmojis[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tv = (convertView as? TextView) ?: TextView(context).apply {
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setPadding(0, dp(6), 0, dp(6))
            }
            val emoji = currentEmojis[position]
            tv.text = emoji
            tv.setOnClickListener {
                recordRecent(emoji)
                listener?.onEmojiSelected(emoji)
            }
            return tv
        }
    }

    private val backspaceRepeat = object : Runnable {
        override fun run() {
            listener?.onBackspaceTap()
            handler.postDelayed(this, 65L)
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(KeyboardTheme.BG)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(258))

        loadRecents()
        if (recents.isNotEmpty()) selectedTab = 0

        // Search emojis launcher pill (keeps NanoVoice's QWERTY keyboard active for live filtering)
        val searchRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(KeyboardTheme.TOOLBAR_BG)
            setPadding(dp(8), dp(5), dp(8), dp(4))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(40))
        }
        val searchPill = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = roundedBg(KeyboardTheme.KEY_BG, dp(16).toFloat())
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(30))
            setOnClickListener { listener?.onOpenSearch() }
        }
        val searchLabel = TextView(context).apply {
            text = "🔍  Search emojis"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(KeyboardTheme.TEXT_SECONDARY)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }
        searchPill.addView(searchLabel)
        searchRow.addView(searchPill)
        addView(searchRow)

        // Top category tab strip
        val tabBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(KeyboardTheme.TOOLBAR_BG)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(38))
        }

        val tabIcons = mutableListOf("🕒")
        tabIcons.addAll(EmojiCatalog.categories.map { it.icon })

        tabIcons.forEachIndexed { idx, icon ->
            val tab = TextView(context).apply {
                text = icon
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener { selectCategory(idx) }
            }
            tabViews.add(tab)
            tabBar.addView(tab)
        }
        addView(tabBar)

        // Fast 8-column emoji grid
        val grid = GridView(context).apply {
            numColumns = 8
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            verticalSpacing = dp(2)
            horizontalSpacing = dp(2)
            setPadding(dp(6), dp(4), dp(6), dp(4))
            adapter = this@EmojiPanelView.adapter
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        addView(grid)

        // Bottom ABC + Backspace bar
        val footer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(6))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(44))
        }

        val abcBtn = TextView(context).apply {
            text = "ABC"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(KeyboardTheme.TEXT_PRIMARY)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            background = roundedBg(KeyboardTheme.KEY_MOD_BG, dp(8).toFloat())
            layoutParams = LayoutParams(dp(64), dp(34))
            setOnClickListener { listener?.onBackToKeyboard() }
        }
        footer.addView(abcBtn)

        footer.addView(View(context).apply { layoutParams = LayoutParams(0, 1, 1f) })

        val bkspBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_backspace)
            contentDescription = "Backspace"
            background = roundedBg(KeyboardTheme.KEY_MOD_BG, dp(8).toFloat())
            layoutParams = LayoutParams(dp(56), dp(34))
            setOnTouchListener { v, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        listener?.onBackspaceTap()
                        handler.postDelayed(backspaceRepeat, 340L)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        handler.removeCallbacks(backspaceRepeat)
                        true
                    }
                    else -> false
                }
            }
        }
        footer.addView(bkspBtn)
        addView(footer)

        selectCategory(selectedTab)
    }

    private fun selectCategory(index: Int) {
        selectedTab = index
        currentEmojis = if (index == 0) {
            if (recents.isEmpty()) EmojiCatalog.categories.first().emojis else recents.toList()
        } else {
            EmojiCatalog.categories.getOrNull(index - 1)?.emojis.orEmpty()
        }
        tabViews.forEachIndexed { i, tv ->
            tv.background = if (i == index) {
                roundedBg(KeyboardTheme.ACCENT_SOFT, dp(8).toFloat())
            } else {
                null
            }
        }
        adapter.notifyDataSetChanged()
    }

    private fun loadRecents() {
        val raw = prefs.getString("recents", "") ?: ""
        recents.clear()
        if (raw.isNotEmpty()) {
            raw.split("|").filter { it.isNotEmpty() }.forEach { recents.add(it) }
        }
    }

    fun recordRecentEmoji(emoji: String) {
        recordRecent(emoji)
        if (selectedTab == 0) {
            selectCategory(0)
        }
    }

    fun getRecentEmojis(): List<String> = recents.toList()

    private fun recordRecent(emoji: String) {
        recents.remove(emoji)
        recents.add(0, emoji)
        while (recents.size > 32) recents.removeAt(recents.lastIndex)
        prefs.edit().putString("recents", recents.joinToString("|")).apply()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(backspaceRepeat)
        super.onDetachedFromWindow()
    }

    fun setPanelHeightPx(heightPx: Int) {
        val lp = layoutParams ?: LayoutParams(LayoutParams.MATCH_PARENT, heightPx)
        if (lp.height != heightPx) {
            lp.height = heightPx
            layoutParams = lp
        }
    }

    private fun roundedBg(fill: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
        }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
