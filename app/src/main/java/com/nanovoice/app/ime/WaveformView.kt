package com.nanovoice.app.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.max

/**
 * Lightweight rolling waveform bar meter for the NanoVoice IME keyboard.
 * Zero allocations during onDraw for smooth 60 Hz rendering at negligible CPU/RAM cost.
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var barCount = 29
    private var levels = FloatArray(barCount)
    private var active = false

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF3DDC97.toInt()
        style = Paint.Style.FILL
    }
    private val idlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF2B2B2B.toInt()
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    fun setBarCount(count: Int) {
        val clamped = count.coerceIn(5, 45)
        if (barCount != clamped) {
            barCount = clamped
            levels = FloatArray(clamped)
            invalidate()
        }
    }

    fun setListening(isListening: Boolean) {
        active = isListening
        if (!isListening) {
            levels.fill(0f)
        }
        invalidate()
    }

    fun pushAmplitude(amp: Float) {
        val clamped = amp.coerceIn(0f, 1f)
        // Shift left and append new sample on the right; mirror visually from center in onDraw
        val half = barCount / 2
        for (i in 0 until half) {
            levels[i] = levels[i + 1]
        }
        levels[half] = clamped
        for (i in barCount - 1 downTo half + 1) {
            levels[i] = levels[i - 1]
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val slotW = w / barCount
        val barW = slotW * 0.48f
        val radius = barW / 2f
        val minBarH = max(barW, h * 0.10f)
        val maxBarH = h * 0.88f
        val centerIdx = barCount / 2f
        val paint = if (active) activePaint else idlePaint

        for (i in 0 until barCount) {
            val distNorm = abs(i - centerIdx) / centerIdx
            val envelope = 1f - 0.45f * distNorm
            val level = if (active) (levels[i] * envelope) else 0f
            val barH = minBarH + (maxBarH - minBarH) * level
            val cx = (i + 0.5f) * slotW
            val top = (h - barH) / 2f
            rect.set(cx - barW / 2f, top, cx + barW / 2f, top + barH)
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }
}
