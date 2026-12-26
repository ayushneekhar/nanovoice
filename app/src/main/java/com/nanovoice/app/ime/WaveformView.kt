package com.nanovoice.app.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Hex Android-style voice-reactive S-shaped dot-matrix oscilloscope visualizer.
 *
 * - 7 rows × auto-calculated columns (~46–56 based on view width), ~1.4dp dot radius, even grid spacing.
 * - Inactive background grid dots in subtle dim gray (#383838 at ~40% alpha).
 * - Real-time center-outward scrolling speech amplitude history modulates a single thin S-shaped
 *   oscilloscope wave: every spoken syllable sends an undulating white S-wave packet expanding
 *   outward from the center toward both pill edges with tight Gaussian vertical falloff (1–2 dots
 *   thick, never filled vertical bars).
 * - During silence / pauses between words, `waveY` collapses strictly to `0f`, flattening cleanly
 *   into a calm, softly lit horizontal center line with zero fake idle bouncing.
 * - Gentle smooth traveling shimmer/pulse across the matrix while finalizing.
 * - 60/90/120fps [postOnAnimation] loop with ZERO allocations in [onDraw] and animation ticks;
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
    private var pendingPeakEnergy = 0f
    private var smoothedEnergy = 0f
    private var scrollAccumSec = 0f
    private var wavePhase = 0f
    private var finalizingPhase = 0f
    private var lastFrameMs = 0L
    private var lastAmpPushMs = 0L

    private var colCount = 48
    private val energyHistory = FloatArray(HexVisualizerMath.HISTORY_CAPACITY)
    private val columnEnergy = FloatArray(HexVisualizerMath.MAX_DOT_COLS)
    private val columnWaveY = FloatArray(HexVisualizerMath.MAX_DOT_COLS)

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
            if (!isAnimatingMode || !isAttachedToWindow || !isShown || windowVisibility != VISIBLE) {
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
                // If no amplitude update arrived recently (e.g. recorder paused or StateFlow idle),
                // relax targetEnergy cleanly to 0 so the S-wave settles flat.
                if (lastAmpPushMs > 0L && (nowMs - lastAmpPushMs) > 180L && targetEnergy > 0f) {
                    targetEnergy = HexVisualizerMath.stepLevel(
                        current = targetEnergy,
                        target = 0f,
                        dtSeconds = dtSec
                    )
                }

                // Preserve brief syllable peaks arriving between render ticks
                val effectiveTarget = max(targetEnergy, pendingPeakEnergy)
                pendingPeakEnergy = 0f

                smoothedEnergy = HexVisualizerMath.stepLevel(
                    current = smoothedEnergy,
                    target = effectiveTarget,
                    dtSeconds = dtSec
                )

                // Advance real-time audio history at fixed step intervals (~45.5 Hz)
                scrollAccumSec += dtSec
                val stepSec = HexVisualizerMath.HISTORY_STEP_SECONDS
                var steps = 0
                while (scrollAccumSec >= stepSec && steps < 4) {
                    pushHistorySample(smoothedEnergy)
                    scrollAccumSec -= stepSec
                    steps++
                }
                if (scrollAccumSec >= stepSec) {
                    scrollAccumSec = 0f
                }

                val subStepFrac = (scrollAccumSec / stepSec).coerceIn(0f, 1f)
                HexVisualizerMath.computeCenterOutwardColumns(
                    cols = colCount,
                    history = energyHistory,
                    historySize = energyHistory.size,
                    liveEnergy = smoothedEnergy,
                    subStepFrac = subStepFrac,
                    outColumns = columnEnergy
                )

                // Advance S-wave carrier phase: fluid while speaking, gentle while silent
                wavePhase += dtSec * HexVisualizerMath.phaseSpeed(smoothedEnergy)
                if (wavePhase > 10000f) {
                    wavePhase -= 10000f
                }

                val cols = colCount
                val colDenom = max(1, cols - 1).toFloat()
                for (c in 0 until cols) {
                    columnWaveY[c] = HexVisualizerMath.computeWaveY(
                        xNorm = c / colDenom,
                        columnEnergy = columnEnergy[c],
                        phase = wavePhase
                    )
                }
            } else if (finalizing) {
                // Gentle continuous traveling pulse/shimmer while finalizing
                finalizingPhase += dtSec * 3.2f
                if (finalizingPhase > 1000f) {
                    finalizingPhase -= 1000f
                }
            }

            invalidate()
            // StateFlow emits again on the next nonzero level. Sleep once the last
            // syllable has scrolled out instead of drawing a flat line at display Hz.
            if (listening && !finalizing && smoothedEnergy == 0f && energyHistory.all { it == 0f }) {
                animRunning = false
                return
            }
            postOnAnimation(this)
        }
    }

    private fun pushHistorySample(sample: Float) {
        for (i in energyHistory.size - 1 downTo 1) {
            energyHistory[i] = energyHistory[i - 1]
        }
        energyHistory[0] = sample
    }

    private fun resetAudioState() {
        targetEnergy = 0f
        pendingPeakEnergy = 0f
        smoothedEnergy = 0f
        scrollAccumSec = 0f
        wavePhase = 0f
        lastFrameMs = 0L
        lastAmpPushMs = 0L
        energyHistory.fill(0f)
        columnEnergy.fill(0f)
        columnWaveY.fill(0f)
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
                resetAudioState()
                finalizingPhase = 0f
            }
            startAnimationLoopIfReady()
        } else if (isFinalizing) {
            resetAudioState()
            finalizingPhase = 0f
            startAnimationLoopIfReady()
        } else {
            stopAnimationLoop()
            resetAudioState()
        }
        invalidate()
    }

    fun pushAmplitude(amp: Float) {
        val clamped = amp.coerceIn(0f, 1f)
        targetEnergy = clamped
        if (clamped > pendingPeakEnergy) {
            pendingPeakEnergy = clamped
        }
        lastAmpPushMs = SystemClock.uptimeMillis()
        if (clamped > 0f && listening && !finalizing && !animRunning) {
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

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) startAnimationLoopIfReady() else stopAnimationLoop()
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
        if (animRunning || !isAnimatingMode || !isAttachedToWindow || !isShown || windowVisibility != VISIBLE) return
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
                        phase = finalizingPhase
                    )
                    dotPaint.color = HexVisualizerMath.blendDotColor(intensity)
                    canvas.drawCircle(cx, cy, dotRadius, dotPaint)
                }
            }
        } else if (listening) {
            for (c in 0 until cols) {
                val cx = gridLeft + c * stepX
                val xNorm = c / colDenom
                val colAmp = columnEnergy[c]
                val waveY = columnWaveY[c]
                for (r in 0 until rows) {
                    val cy = gridTop + r * stepY
                    val intensity = HexVisualizerMath.computeWaveDotIntensity(
                        row = r,
                        rows = rows,
                        waveY = waveY,
                        columnEnergy = colAmp,
                        xNorm = xNorm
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
}
