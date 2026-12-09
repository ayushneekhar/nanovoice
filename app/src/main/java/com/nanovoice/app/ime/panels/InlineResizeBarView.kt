package com.nanovoice.app.ime.panels

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.data.KeyboardAlignment
import com.nanovoice.app.ime.KeyboardTheme

/**
 * Compact live inline keyboard resize bar shown right above the QWERTY keys so the user
 * can dial in vertical height (70%–120%), horizontal width (75%–100%), and alignment live
 * over any open app.
 */
class InlineResizeBarView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onAdjustHeight(newPercent: Int)
        fun onAdjustWidth(newPercent: Int)
        fun onSelectAlignment(alignment: KeyboardAlignment)
        fun onResetSize()
        fun onDone()
    }

    var listener: Listener? = null

    private var heightPct = AppSettings.DEFAULT_KEYBOARD_HEIGHT_PERCENT
    private var widthPct = AppSettings.DEFAULT_KEYBOARD_WIDTH_PERCENT
    private var alignment = KeyboardAlignment.CENTER

    private val heightValueLabel: TextView
    private val widthValueLabel: TextView
    private val alignRow: LinearLayout
    private val alignLeftBtn: TextView
    private val alignCenterBtn: TextView
    private val alignRightBtn: TextView

    init {
        orientation = VERTICAL
        setBackgroundColor(KeyboardTheme.TOOLBAR_BG)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

        // Row 1: Height controls | Width controls | Done
        val row1 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        row1.addView(label("H:"))
        row1.addView(stepBtn("−") {
            val next = (heightPct - 5).coerceAtLeast(AppSettings.MIN_KEYBOARD_HEIGHT_PERCENT)
            listener?.onAdjustHeight(next)
        })
        heightValueLabel = valueChip("88%")
        row1.addView(heightValueLabel)
        row1.addView(stepBtn("+") {
            val next = (heightPct + 5).coerceAtMost(AppSettings.MAX_KEYBOARD_HEIGHT_PERCENT)
            listener?.onAdjustHeight(next)
        })

        row1.addView(View(context).apply { layoutParams = LayoutParams(dp(10), 1) })

        row1.addView(label("W:"))
        row1.addView(stepBtn("−") {
            val next = (widthPct - 5).coerceAtLeast(AppSettings.MIN_KEYBOARD_WIDTH_PERCENT)
            listener?.onAdjustWidth(next)
        })
        widthValueLabel = valueChip("100%")
        row1.addView(widthValueLabel)
        row1.addView(stepBtn("+") {
            val next = (widthPct + 5).coerceAtMost(AppSettings.MAX_KEYBOARD_WIDTH_PERCENT)
            listener?.onAdjustWidth(next)
        })

        row1.addView(View(context).apply { layoutParams = LayoutParams(0, 1, 1f) })

        val doneBtn = TextView(context).apply {
            text = "Done"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFF000000.toInt())
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = pillBg(KeyboardTheme.ACCENT, dp(8).toFloat())
            setOnClickListener { listener?.onDone() }
        }
        row1.addView(doneBtn)
        addView(row1)

        // Row 2: Alignment (when width < 100%) + Reset
        alignRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        alignRow.addView(label("Align:"))
        alignLeftBtn = alignBtn("Left") { listener?.onSelectAlignment(KeyboardAlignment.LEFT) }
        alignCenterBtn = alignBtn("Center") { listener?.onSelectAlignment(KeyboardAlignment.CENTER) }
        alignRightBtn = alignBtn("Right") { listener?.onSelectAlignment(KeyboardAlignment.RIGHT) }
        alignRow.addView(alignLeftBtn)
        alignRow.addView(alignCenterBtn)
        alignRow.addView(alignRightBtn)
        alignRow.addView(View(context).apply { layoutParams = LayoutParams(0, 1, 1f) })

        val resetBtn = TextView(context).apply {
            text = "Reset"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(KeyboardTheme.TEXT_SECONDARY)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = pillBg(KeyboardTheme.KEY_MOD_BG, dp(7).toFloat())
            setOnClickListener { listener?.onResetSize() }
        }
        alignRow.addView(resetBtn)
        addView(alignRow)
    }

    fun render(heightPercent: Int, widthPercent: Int, align: KeyboardAlignment) {
        heightPct = heightPercent
        widthPct = widthPercent
        alignment = align
        heightValueLabel.text = "$heightPercent%"
        widthValueLabel.text = "$widthPercent%"

        val showAlign = widthPercent < 100
        alignLeftBtn.visibility = if (showAlign) View.VISIBLE else View.GONE
        alignCenterBtn.visibility = if (showAlign) View.VISIBLE else View.GONE
        alignRightBtn.visibility = if (showAlign) View.VISIBLE else View.GONE
        alignRow.getChildAt(0).visibility = if (showAlign) View.VISIBLE else View.GONE

        styleAlignBtn(alignLeftBtn, align == KeyboardAlignment.LEFT)
        styleAlignBtn(alignCenterBtn, align == KeyboardAlignment.CENTER)
        styleAlignBtn(alignRightBtn, align == KeyboardAlignment.RIGHT)
    }

    private fun styleAlignBtn(btn: TextView, selected: Boolean) {
        btn.background = pillBg(
            if (selected) KeyboardTheme.ACCENT_SOFT else KeyboardTheme.KEY_MOD_BG,
            dp(7).toFloat(),
            if (selected) KeyboardTheme.ACCENT_BORDER else 0
        )
        btn.setTextColor(if (selected) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_SECONDARY)
    }

    private fun label(text: String): TextView = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        setTextColor(KeyboardTheme.TEXT_SECONDARY)
        setPadding(0, 0, dp(4), 0)
    }

    private fun stepBtn(sym: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = sym
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(KeyboardTheme.TEXT_PRIMARY)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        background = pillBg(KeyboardTheme.KEY_BG, dp(7).toFloat())
        layoutParams = LayoutParams(dp(28), dp(28))
        setOnClickListener { onClick() }
    }

    private fun valueChip(initial: String): TextView = TextView(context).apply {
        text = initial
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        setTextColor(KeyboardTheme.ACCENT)
        typeface = Typeface.MONOSPACE
        layoutParams = LayoutParams(dp(42), dp(28))
    }

    private fun alignBtn(text: String, onClick: () -> Unit): TextView = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        setPadding(dp(9), dp(4), dp(9), dp(4))
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(5)
        }
        setOnClickListener { onClick() }
    }

    private fun pillBg(fill: Int, radiusPx: Float, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            if (stroke != 0) setStroke(dp(1), stroke)
        }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
