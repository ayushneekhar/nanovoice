package com.nanovoice.app.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View

/**
 * Full-IME non-intercepting overlay view rendered above the prediction bar & keyboard.
 *
 * Draws:
 * 1. Floating key-press preview ("flag") above the pressed key without ever clipping at the top edge.
 * 2. Exact SwiftKey 4-key slide-to-select punctuation popup (`!  ,  .  ?`) with tall highlighted
 *    active column anchored directly over `.` or `,`.
 */
class KeyboardOverlayView(context: Context) : View(context) {

    data class KeyPreviewState(
        val label: String,
        val anchorCenterX: Float,
        val anchorTopY: Float,
        val keyWidth: Float,
        val keyHeight: Float,
        val isAccent: Boolean = false
    )

    data class PunctPopupState(
        val items: List<String>,
        val selectedIndex: Int,
        val popupRect: RectF
    )

    private var keyPreview: KeyPreviewState? = null
    private var punctPopup: PunctPopupState? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.POPUP_BG
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.POPUP_BORDER
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.POPUP_SHADOW
        style = Paint.Style.FILL
    }
    private val selectedColPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.POPUP_SELECTED_BG
        style = Paint.Style.FILL
    }
    private val previewTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.TEXT_PRIMARY
        textAlign = Paint.Align.CENTER
        textSize = sp(28f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val popupTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.TEXT_PRIMARY
        textAlign = Paint.Align.CENTER
        textSize = sp(25f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }

    private val scratchRect = RectF()
    private val shadowRect = RectF()
    private val colRect = RectF()

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(widthMeasureSpec)
        } else {
            0
        }
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            0
        }
        setMeasuredDimension(w, h)
    }

    fun showKeyPreview(state: KeyPreviewState?) {
        if (keyPreview == state) return
        keyPreview = state
        invalidate()
    }

    fun showPunctPopup(state: PunctPopupState?) {
        if (punctPopup == state) return
        punctPopup = state
        invalidate()
    }

    fun clearAll() {
        if (keyPreview != null || punctPopup != null) {
            keyPreview = null
            punctPopup = null
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val preview = keyPreview
        if (preview != null && punctPopup == null) {
            drawKeyPreview(canvas, preview)
        }

        val popup = punctPopup
        if (popup != null) {
            drawPunctPopup(canvas, popup)
        }
    }

    private fun drawKeyPreview(canvas: Canvas, state: KeyPreviewState) {
        val w = (state.keyWidth * 1.38f).coerceAtLeast(dp(44f))
        val h = (state.keyHeight * 1.18f).coerceAtLeast(dp(54f))
        val halfW = w / 2f
        val left = (state.anchorCenterX - halfW).coerceIn(dp(4f), (width - w - dp(4f)).coerceAtLeast(dp(4f)))
        val bottom = state.anchorTopY - dp(6f)
        val top = (bottom - h).coerceAtLeast(dp(2f))
        val r = dp(10f)

        shadowRect.set(left, top + dp(3f), left + w, top + h + dp(4f))
        canvas.drawRoundRect(shadowRect, r, r, shadowPaint)

        scratchRect.set(left, top, left + w, top + h)
        canvas.drawRoundRect(scratchRect, r, r, bgPaint)
        canvas.drawRoundRect(scratchRect, r, r, borderPaint)

        previewTextPaint.color = if (state.isAccent) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_PRIMARY
        val fm = previewTextPaint.fontMetrics
        val cy = scratchRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(state.label, scratchRect.centerX(), cy, previewTextPaint)
    }

    private fun drawPunctPopup(canvas: Canvas, state: PunctPopupState) {
        val rect = state.popupRect
        val r = dp(12f)

        // Elevation shadow
        shadowRect.set(rect.left - dp(1f), rect.top + dp(3f), rect.right + dp(1f), rect.bottom + dp(5f))
        canvas.drawRoundRect(shadowRect, r, r, shadowPaint)

        // Outer rounded dark container matching SwiftKey screenshot
        canvas.drawRoundRect(rect, r, r, bgPaint)
        canvas.drawRoundRect(rect, r, r, borderPaint)

        val count = state.items.size.coerceAtLeast(1)
        val colW = rect.width() / count

        // Highlighted full-height column pill (exact match to SwiftKey's tall column highlight)
        val selIdx = state.selectedIndex.coerceIn(0, count - 1)
        val colLeft = rect.left + selIdx * colW
        val colPad = dp(2f)
        colRect.set(colLeft + colPad, rect.top + colPad, colLeft + colW - colPad, rect.bottom - colPad)
        canvas.drawRoundRect(colRect, dp(10f), dp(10f), selectedColPaint)

        // Draw `!`, `,`, `.`, `?` centered horizontally and positioned in the upper-middle third (just above thumb!)
        val fm = popupTextPaint.fontMetrics
        val labelY = rect.top + rect.height() * 0.34f - (fm.ascent + fm.descent) / 2f
        for (i in 0 until count) {
            val cx = rect.left + (i + 0.5f) * colW
            popupTextPaint.color = if (i == selIdx) KeyboardTheme.TEXT_PRIMARY else 0xFFE0E0E0.toInt()
            canvas.drawText(state.items[i], cx, labelY, popupTextPaint)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
}
