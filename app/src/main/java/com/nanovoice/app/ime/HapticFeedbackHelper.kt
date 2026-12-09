package com.nanovoice.app.ime

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Crisp, low-latency haptic engine tuned for flagship linear actuators (e.g. Samsung S23 Ultra).
 * Supports configurable duration & sharpness intensity with distinct micro-ticks for cursor scrubbing
 * and SwiftKey slide-to-select popups.
 */
class HapticFeedbackHelper(context: Context) {

    private val vibrator: Vibrator? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    } catch (_: Exception) {
        null
    }

    private val hasAmplitude: Boolean = try {
        vibrator?.hasAmplitudeControl() == true
    } catch (_: Exception) {
        false
    }

    @Volatile var enabled: Boolean = true
    @Volatile var durationMs: Int = 12
    @Volatile var amplitude: Int = 185

    /** Sharp mechanical key-tap click. */
    fun tap() {
        if (!enabled) return
        vibrateOneShot(durationMs.coerceIn(4, 40).toLong(), amplitude.coerceIn(30, 255))
    }

    /** Ultra-crisp micro-tick for spacebar cursor stepping & popup item switching. */
    fun tick() {
        if (!enabled) return
        val v = vibrator ?: return
        try {
            if (hasAmplitude) {
                val dur = (durationMs / 2).coerceIn(4, 14).toLong()
                val amp = (amplitude * 0.85f).toInt().coerceIn(30, 255)
                v.vibrate(VibrationEffect.createOneShot(dur, amp))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            } else {
                v.vibrate(VibrationEffect.createOneShot(6L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Exception) {
        }
    }

    /** Slightly firmer snap when activating long-press popup or deleting a full word. */
    fun longPress() {
        if (!enabled) return
        val dur = (durationMs + 5).coerceIn(8, 45).toLong()
        val amp = (amplitude + 30).coerceIn(60, 255)
        vibrateOneShot(dur, amp)
    }

    private fun vibrateOneShot(ms: Long, amp: Int) {
        val v = vibrator ?: return
        try {
            if (!v.hasVibrator()) return
            val effect = if (hasAmplitude) {
                VibrationEffect.createOneShot(ms, amp)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && ms <= 10L) {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            } else {
                VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
            }
            v.vibrate(effect)
        } catch (_: Exception) {
        }
    }
}
