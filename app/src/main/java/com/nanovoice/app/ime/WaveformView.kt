package com.nanovoice.app.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import kotlin.math.PI
import kotlin.math.min

/**
 * Hex Android-style fine dot-matrix oscilloscope wave visualizer.
 *
 * - 7 rows × auto-calculated columns (~46–56 based on view width), ~1.4dp dot radius, even grid spacing.
 * - Inactive background grid dots in subtle dim gray (#383838 at ~40% alpha).
 * - Audio-reactive multi-harmonic traveling wave illuminating dots in crisp white (#FFFFFF)
 *   with smooth Gaussian vertical distance falloff and subtle horizontal edge fade.
 * - Gentle smooth traveling shimmer/pulse across the matrix while finalizing.
 * - 60fps [postOnAnimation] loop with ZERO allocations in [onDraw] and animation ticks;
 *   stops cleanly whenever inactive, hidden, or detached.
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var listening = false
    private var finalizing = false
    private var animRunning = false

    private var targetEnergy = 0f
    private var smoothedEnergy = 0f
    private var phase = 0f
    private var lastFrameMs = 0L
    private var lastAmpPushMs = 0L

    private var colCount = 48
    private var columnWaveY = FloatArray(HexVisualizerMath.MAX_DOT_COLS)

    private val preferredDotRadiusPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, 1.4f, resources.displayMetrics
    )

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val isAnimatingMode: Boolean
        get() = listening || finalizing

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!isAnimatingMode || !isAttachedToWindow || visibility != VISIBLE) {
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

            if (listening && !finalizing) {
                // Gently relax energy toward idle if no amplitude push arrived recently
                if (lastAmpPushMs > 0L && (nowMs - lastAmpPushMs) > 130L) {
                    targetEnergy *= 0.88f
                    if (targetEnergy < 0.002f) targetEnergy = 0f
                }

                smoothedEnergy = HexVisualizerMath.stepLevel(
                    current = smoothedEnergy,
                    target = targetEnergy,
                    dtSeconds = dtSec
                )

                // Fluid wave travel speed: serene during pauses, lively during active speech
                val phaseSpeed = 4.2f + smoothedEnergy * 3.8f
                phase += dtSec * phaseSpeed
                if (phase > TWO_PI * 200f) {
                    phase -= TWO_PI * 200f
                }

                val cols = colCount
                val denom = (cols - 1).coerceAtLeast(1).toFloat()
                for (c in 0 until cols) {
                    val xNorm = c / denom
                    columnWaveY[c] = HexVisualizerMath.computeWaveY(
                        xNorm = xNorm,
                        energy = smoothedEnergy,
                        phase = phase
                    )
                }
            } else if (finalizing) {
                // Gentle continuous traveling pulse/shimmer while finalizing
                phase += dtSec * 3.2f
                if (phase > 1000f) {
                    phase -= 1000f
                }
            }

            invalidate()
            postOnAnimation(this)
        }
    }

    fun setListening(isListening: Boolean) {
        setVisualizerState(isListening = isListening, isFinalizing = false)
    }

    fun setVisualizerState(isListening: Boolean, isFinalizing: Boolean) {
        if (listening == isListening && finalizing == isFinalizing) return
        val wasAnimating = isAnimatingMode
        listening = isListening
        finalizing = isFinalizing

        if (isListening && !isFinalizing) {
            if (!wasAnimating) {
                targetEnergy = 0f
                smoothedEnergy = 0f
                phase = 0f
                lastFrameMs = 0L
                lastAmpPushMs = 0L
                columnWaveY.fill(0f)
            }
            startAnimationLoopIfReady()
        } else if (isFinalizing) {
            targetEnergy = 0f
            smoothedEnergy = 0f
            phase = 0f
            lastFrameMs = 0L
            startAnimationLoopIfReady()
        } else {
            stopAnimationLoop()
            targetEnergy = 0f
            smoothedEnergy = 0f
            columnWaveY.fill(0f)
        }
        invalidate()
    }

    fun pushAmplitude(amp: Float) {
        val clamped = amp.coerceIn(0f, 1f)
        targetEnergy = clamped
        lastAmpPushMs = SystemClock.uptimeMillis()
        if (listening && !finalizing && !animRunning) {
            startAnimationLoopIfReady()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeColumnCount(w, h)
    }

    private fun recomputeColumnCount(w: Int, h: Int) {
        val usableW = (w - paddingLeft - paddingRight).toFloat()
        val usableH = (h - paddingTop - paddingBottom).toFloat()
        colCount = HexVisualizerMath.computeColumnCount(usableW, usableH, HexVisualizerMath.DOT_ROWS)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isAnimatingMode) {
            startAnimationLoopIfReady()
        }
    }

    override fun onDetachedFromWindow() {
        stopAnimationLoop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAnimatingMode) {
            startAnimationLoopIfReady()
        } else if (visibility != VISIBLE) {
            stopAnimationLoop()
        }
    }

    private fun startAnimationLoopIfReady() {
        if (animRunning || !isAnimatingMode || !isAttachedToWindow || visibility != VISIBLE) return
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
        val availW = (width - paddingLeft - paddingRight).toFloat()
        val availH = (height - paddingTop - paddingBottom).toFloat()
        if (availW <= 0f || availH <= 0f) return

        val rows = HexVisualizerMath.DOT_ROWS
        val cols = colCount
        if (cols <= 1 || rows <= 1) return

        // Inset grid centers by dot radius so outer dots never clip against padding bounds
        val maxRadiusFromH = (availH / (rows - 1).toFloat()) * 0.34f
        val maxRadiusFromW = (availW / (cols - 1).toFloat()) * 0.34f
        val dotRadius = min(preferredDotRadiusPx, min(maxRadiusFromH, maxRadiusFromW)).coerceAtLeast(1f)

        val gridLeft = paddingLeft + dotRadius
        val gridTop = paddingTop + dotRadius
        val gridW = (availW - dotRadius * 2f).coerceAtLeast(1f)
        val gridH = (availH - dotRadius * 2f).coerceAtLeast(1f)

        val stepX = gridW / (cols - 1).toFloat()
        val stepY = gridH / (rows - 1).toFloat()
        val colDenom = (cols - 1).toFloat()

        if (finalizing) {
            for (c in 0 until cols) {
                val cx = gridLeft + c * stepX
                for (r in 0 until rows) {
                    val cy = gridTop + r * stepY
                    val intensity = HexVisualizerMath.computeFinalizingDotIntensity(
                        col = c,
                        cols = cols,
                        row = r,
                        rows = rows,
                        phase = phase
                    )
                    dotPaint.color = HexVisualizerMath.blendDotColor(intensity)
                    canvas.drawCircle(cx, cy, dotRadius, dotPaint)
                }
            }
        } else if (listening) {
            val energy = smoothedEnergy
            for (c in 0 until cols) {
                val cx = gridLeft + c * stepX
                val xNorm = c / colDenom
                val waveY = columnWaveY[c]
                for (r in 0 until rows) {
                    val cy = gridTop + r * stepY
                    val intensity = HexVisualizerMath.computeDotIntensity(
                        row = r,
                        rows = rows,
                        waveY = waveY,
                        xNorm = xNorm,
                        energy = energy
                    )
                    dotPaint.color = HexVisualizerMath.blendDotColor(intensity)
                    canvas.drawCircle(cx, cy, dotRadius, dotPaint)
                }
            }
        } else {
            dotPaint.color = HexVisualizerMath.INACTIVE_DOT_COLOR
            for (c in 0 until cols) {
                val cx = gridLeft + c * stepX
                for (r in 0 until rows) {
                    val cy = gridTop + r * stepY
                    canvas.drawCircle(cx, cy, dotRadius, dotPaint)
                }
            }
        }
    }

    companion object {
        private const val TWO_PI = (PI * 2.0).toFloat()
    }
}
