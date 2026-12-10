package com.nanovoice.app.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import kotlin.math.PI
import kotlin.math.max

/**
 * Hex-keyboard-style organic voice visualizer for the NanoVoice IME.
 *
 * - 60fps animation loop driven via [postOnAnimation] only while [active] and visible/attached
 *   (zero idle battery drain when inactive or off-screen).
 * - Symmetrical centered pill bars with a smooth bell-curve envelope, organic idle breathing,
 *   multi-harmonic traveling ripples, and frame-rate-independent fast-rise / silky-decay physics.
 * - Zero allocations in [onDraw] and animation ticks.
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var barCount = DEFAULT_BAR_COUNT
    private var levels = FloatArray(barCount)
    private var active = false
    private var animRunning = false

    private var targetEnergy = 0f
    private var smoothedEnergy = 0f
    private var phase = 0f
    private var lastFrameMs = 0L
    private var lastAmpPushMs = 0L

    private val minBarWidthPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, 2.5f, resources.displayMetrics
    )
    private val maxBarWidthPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, 4.5f, resources.displayMetrics
    )

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.ACCENT
        style = Paint.Style.FILL
    }
    private val idlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF2B2B2B.toInt()
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!active || !isAttachedToWindow || visibility != VISIBLE) {
                animRunning = false
                return
            }

            val nowMs = SystemClock.uptimeMillis()
            val dtSec = if (lastFrameMs > 0L) {
                ((nowMs - lastFrameMs) / 1000f).coerceIn(0.004f, 0.05f)
            } else {
                HexVisualizerMath.REF_DT_60FPS
            }
            lastFrameMs = nowMs

            // If no amplitude update has arrived recently, gently relax target energy toward 0
            if (lastAmpPushMs > 0L && (nowMs - lastAmpPushMs) > 140L) {
                targetEnergy *= 0.90f
                if (targetEnergy < 0.002f) targetEnergy = 0f
            }

            // Smooth overall energy with fast rise, gentle decay
            smoothedEnergy = HexVisualizerMath.stepBarLevel(
                current = smoothedEnergy,
                target = targetEnergy,
                dtSeconds = dtSec,
                riseAlpha60 = 0.42f,
                decayAlpha60 = 0.16f
            )

            // Advance continuous wave phase (subtly livelier during speech, serene during pauses)
            val phaseSpeed = 2.6f + smoothedEnergy * 2.2f
            phase += dtSec * phaseSpeed
            if (phase > TWO_PI * 100f) {
                phase -= TWO_PI * 100f
            }

            for (i in 0 until barCount) {
                val target = HexVisualizerMath.computeBarTarget(
                    index = i,
                    barCount = barCount,
                    energy = smoothedEnergy,
                    phase = phase
                )
                levels[i] = HexVisualizerMath.stepBarLevel(
                    current = levels[i],
                    target = target,
                    dtSeconds = dtSec
                )
            }

            invalidate()
            postOnAnimation(this)
        }
    }

    fun setBarCount(count: Int) {
        val clamped = count.coerceIn(5, 45)
        if (barCount != clamped) {
            barCount = clamped
            levels = FloatArray(clamped)
            invalidate()
        }
    }

    fun setListening(isListening: Boolean) {
        if (active == isListening) return
        active = isListening
        if (isListening) {
            targetEnergy = 0f
            smoothedEnergy = 0f
            lastFrameMs = 0L
            lastAmpPushMs = 0L
            startAnimationLoopIfReady()
        } else {
            stopAnimationLoop()
            targetEnergy = 0f
            smoothedEnergy = 0f
            levels.fill(0f)
        }
        invalidate()
    }

    fun pushAmplitude(amp: Float) {
        val clamped = amp.coerceIn(0f, 1f)
        targetEnergy = clamped
        lastAmpPushMs = SystemClock.uptimeMillis()
        if (active && !animRunning) {
            startAnimationLoopIfReady()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active) {
            startAnimationLoopIfReady()
        }
    }

    override fun onDetachedFromWindow() {
        stopAnimationLoop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && active) {
            startAnimationLoopIfReady()
        } else if (visibility != VISIBLE) {
            stopAnimationLoop()
        }
    }

    private fun startAnimationLoopIfReady() {
        if (animRunning || !active || !isAttachedToWindow || visibility != VISIBLE) return
        animRunning = true
        lastFrameMs = SystemClock.uptimeMillis()
        postOnAnimation(frameRunnable)
    }

    private fun stopAnimationLoop() {
        if (!animRunning) return
        animRunning = false
        removeCallbacks(frameRunnable)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || barCount <= 0) return

        val slotW = w / barCount
        val barW = (slotW * 0.38f).coerceIn(minBarWidthPx, maxBarWidthPx).coerceAtMost(slotW * 0.65f)
        val radius = barW * 0.5f
        val minBarH = max(barW, h * 0.14f)
        val maxBarH = h * 0.94f

        for (i in 0 until barCount) {
            val level = if (active) levels[i] else 0f
            val barH = minBarH + (maxBarH - minBarH) * level
            val cx = (i + 0.5f) * slotW
            val top = (h - barH) * 0.5f
            rect.set(cx - radius, top, cx + radius, top + barH)
            if (active) {
                activePaint.color = HexVisualizerMath.modulatedMintColor(level)
                canvas.drawRoundRect(rect, radius, radius, activePaint)
            } else {
                canvas.drawRoundRect(rect, radius, radius, idlePaint)
            }
        }
    }

    companion object {
        private const val DEFAULT_BAR_COUNT = 19
        private const val TWO_PI = (PI * 2.0).toFloat()
    }
}
