package com.nanovoice.app.ime.panels

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.nanovoice.app.ime.KeyboardTheme

/**
 * SwiftKey-style Cursor & Text Edit Panel:
 * - Arrow D-pad (Up, Down, Left, Right with hold-to-repeat)
 * - Home / End line navigation
 * - Select toggle (holds virtual SHIFT while navigating arrows)
 * - Select All, Copy, Cut, Paste, Backspace, and ABC return
 */
class CursorEditPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onArrowKey(keyCode: Int, shiftHeld: Boolean)
        fun onSelectAll()
        fun onCopy()
        fun onCut()
        fun onPaste()
        fun onBackspaceTap()
        fun onBackToKeyboard()
    }

    var listener: Listener? = null

    private var selectMode = false
    private val selectBtn: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var repeatingKeyCode: Int? = null

    private val repeatRunnable = object : Runnable {
        override fun run() {
            val code = repeatingKeyCode ?: return
            if (code == KeyEvent.KEYCODE_DEL) {
                listener?.onBackspaceTap()
            } else {
                listener?.onArrowKey(code, selectMode)
            }
            handler.postDelayed(this, 65L)
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(KeyboardTheme.BG)
        setPadding(dp(10), dp(10), dp(10), dp(10))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(258))

        // Row 1: Select All | Copy | Cut | Paste
        val actionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(42)).apply { bottomMargin = dp(10) }
        }
        actionRow.addView(createActionButton("Select All") { listener?.onSelectAll() })
        actionRow.addView(spacer(dp(6)))
        actionRow.addView(createActionButton("Copy") { listener?.onCopy() })
        actionRow.addView(spacer(dp(6)))
        actionRow.addView(createActionButton("Cut") { listener?.onCut() })
        actionRow.addView(spacer(dp(6)))
        actionRow.addView(createActionButton("Paste") { listener?.onPaste() })
        addView(actionRow)

        // Row 2: [Home] | [▲] | [End]
        val row2 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(8) }
        }
        row2.addView(createRepeatableNavButton("⇤ Home", KeyEvent.KEYCODE_MOVE_HOME, isAccent = false))
        row2.addView(spacer(dp(8)))
        row2.addView(createRepeatableNavButton("▲", KeyEvent.KEYCODE_DPAD_UP, isAccent = false))
        row2.addView(spacer(dp(8)))
        row2.addView(createRepeatableNavButton("End ⇥", KeyEvent.KEYCODE_MOVE_END, isAccent = false))
        addView(row2)

        // Row 3: [◀] | [Select] | [▶]
        val row3 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(8) }
        }
        row3.addView(createRepeatableNavButton("◀", KeyEvent.KEYCODE_DPAD_LEFT, isAccent = false))
        row3.addView(spacer(dp(8)))
        selectBtn = createActionButton("Select") {
            selectMode = !selectMode
            updateSelectButtonStyle()
        }
        row3.addView(selectBtn)
        row3.addView(spacer(dp(8)))
        row3.addView(createRepeatableNavButton("▶", KeyEvent.KEYCODE_DPAD_RIGHT, isAccent = false))
        addView(row3)

        // Row 4: [ABC] | [▼] | [⌫]
        val row4 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val abcBtn = createActionButton("ABC") {
            selectMode = false
            updateSelectButtonStyle()
            listener?.onBackToKeyboard()
        }.apply {
            setTextColor(KeyboardTheme.ACCENT)
        }
        row4.addView(abcBtn)
        row4.addView(spacer(dp(8)))
        row4.addView(createRepeatableNavButton("▼", KeyEvent.KEYCODE_DPAD_DOWN, isAccent = false))
        row4.addView(spacer(dp(8)))
        row4.addView(createRepeatableNavButton("⌫", KeyEvent.KEYCODE_DEL, isAccent = false))
        addView(row4)

        updateSelectButtonStyle()
    }

    fun resetSelectMode() {
        selectMode = false
        updateSelectButtonStyle()
    }

    fun setPanelHeightPx(heightPx: Int) {
        val lp = layoutParams ?: LayoutParams(LayoutParams.MATCH_PARENT, heightPx)
        if (lp.height != heightPx) {
            lp.height = heightPx
            layoutParams = lp
        }
    }

    private fun updateSelectButtonStyle() {
        if (selectMode) {
            selectBtn.background = roundedBg(KeyboardTheme.ACCENT, dp(10).toFloat())
            selectBtn.setTextColor(0xFF000000.toInt())
            selectBtn.text = "Selecting"
        } else {
            selectBtn.background = roundedBg(KeyboardTheme.KEY_MOD_BG, dp(10).toFloat())
            selectBtn.setTextColor(KeyboardTheme.TEXT_PRIMARY)
            selectBtn.text = "Select"
        }
    }

    private fun createActionButton(label: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(KeyboardTheme.TEXT_PRIMARY)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            background = roundedBg(KeyboardTheme.KEY_MOD_BG, dp(10).toFloat())
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener { onClick() }
        }

    private fun createRepeatableNavButton(label: String, keyCode: Int, isAccent: Boolean): TextView =
        TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (label.length == 1) 18f else 13f)
            setTextColor(if (isAccent) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_PRIMARY)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            background = roundedBg(KeyboardTheme.KEY_BG, dp(10).toFloat())
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            setOnTouchListener { v, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        v.background = roundedBg(KeyboardTheme.KEY_BG_PRESSED, dp(10).toFloat())
                        if (keyCode == KeyEvent.KEYCODE_DEL) {
                            listener?.onBackspaceTap()
                        } else {
                            listener?.onArrowKey(keyCode, selectMode)
                        }
                        repeatingKeyCode = keyCode
                        handler.removeCallbacks(repeatRunnable)
                        handler.postDelayed(repeatRunnable, 320L)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        v.background = roundedBg(KeyboardTheme.KEY_BG, dp(10).toFloat())
                        repeatingKeyCode = null
                        handler.removeCallbacks(repeatRunnable)
                        true
                    }
                    else -> false
                }
            }
        }

    private fun spacer(widthPx: Int): View = View(context).apply {
        layoutParams = LayoutParams(widthPx, 1)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(repeatRunnable)
        super.onDetachedFromWindow()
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
