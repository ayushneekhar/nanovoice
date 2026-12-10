package com.nanovoice.app.ime

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.data.HapticStyle

/**
 * Hardware-primitive LRA haptic engine tuned for razor-sharp "tuk-tuk-tuk" mechanical clicks
 * on flagship linear actuators (Samsung S23 Ultra, Pixel, etc.).
 *
 * Uses `VibrationEffect.Composition.PRIMITIVE_CLICK` + `VibrationAttributes.USAGE_TOUCH` (API 33+)
 * so Samsung One UI routes clicks through the zero-latency touch LRA channel instead of ramped
 * one-shot vibrations.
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

    private val supportsPrimitiveClick: Boolean = try {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            vibrator?.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK) == true
    } catch (_: Exception) {
        false
    }

    private val supportsPrimitiveTick: Boolean = try {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            vibrator?.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK) == true
    } catch (_: Exception) {
        false
    }

    private val touchAttributes: VibrationAttributes? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_TOUCH)
                    .build()
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

    @Volatile var enabled: Boolean = true
    @Volatile var style: HapticStyle = HapticStyle.SHARP_CLICK
    @Volatile var scale: Float = AppSettings.DEFAULT_HAPTIC_SCALE
    @Volatile var durationMs: Int = AppSettings.DEFAULT_HAPTIC_DURATION_MS

    fun applySettings(s: AppSettings) {
        enabled = s.hapticEnabled
        style = s.hapticStyle
        scale = s.hapticScale
        durationMs = s.hapticDurationMs
    }

    /** Ultra-sharp key-tap feedback matching the user's selected [HapticStyle]. */
    fun tap(anchorView: View? = null) {
        if (!enabled) return
        val s = scale.coerceIn(AppSettings.MIN_HAPTIC_SCALE, AppSettings.MAX_HAPTIC_SCALE)
        when (style) {
            HapticStyle.SHARP_CLICK -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && supportsPrimitiveClick) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, s)
                        .compose()
                    dispatch(effect)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    dispatch(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                } else {
                    vibratePulse(4L, 255)
                }
            }

            HapticStyle.CRISP_TICK -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && supportsPrimitiveTick) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, s)
                        .compose()
                    dispatch(effect)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    dispatch(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                } else {
                    vibratePulse(3L, 220)
                }
            }

            HapticStyle.HEAVY_CLICK -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    dispatch(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
                } else {
                    vibratePulse(7L, 255)
                }
            }

            HapticStyle.SYSTEM_KEY_TAP -> {
                val performed = try {
                    @Suppress("DEPRECATION")
                    anchorView?.performHapticFeedback(
                        HapticFeedbackConstants.KEYBOARD_TAP,
                        HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                    ) == true
                } catch (_: Exception) {
                    false
                }
                if (!performed) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        dispatch(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                    } else {
                        vibratePulse(5L, 255)
                    }
                }
            }

            HapticStyle.ULTRA_SHORT_PULSE -> {
                val ms = durationMs.coerceIn(AppSettings.MIN_HAPTIC_DURATION_MS, AppSettings.MAX_HAPTIC_DURATION_MS).toLong()
                vibratePulse(ms, 255)
            }
        }
    }

    /** Crisp micro-tick for spacebar cursor stepping, SwiftKey punctuation popup, & rapid backspace. */
    fun tick(anchorView: View? = null, intensity: Float = 1.0f) {
        if (!enabled) return
        val mult = intensity.coerceIn(0.35f, 1.0f)
        val s = (scale * 0.72f * mult).coerceIn(0.18f, 0.90f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && supportsPrimitiveTick) {
            val effect = VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, s)
                .compose()
            dispatch(effect)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            dispatch(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        } else if (anchorView != null) {
            try {
                anchorView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            } catch (_: Exception) {
            }
        } else {
            val pulseMs = if (mult < 0.75f) 2L else 3L
            val amp = (200f * mult).toInt().coerceIn(80, 200)
            vibratePulse(pulseMs, amp)
        }
    }

    /** Distinct sharp snap when activating long-press popup or deleting a whole word. */
    fun longPress(anchorView: View? = null) {
        if (!enabled) return
        val boosted = (scale + 0.15f).coerceIn(0.55f, 1.0f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && supportsPrimitiveClick) {
            val effect = VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, boosted)
                .compose()
            dispatch(effect)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            dispatch(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
        } else if (anchorView != null) {
            try {
                anchorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            } catch (_: Exception) {
            }
        } else {
            vibratePulse(8L, 255)
        }
    }

    private fun vibratePulse(ms: Long, amp: Int) {
        val effect = if (hasAmplitude) {
            VibrationEffect.createOneShot(ms, amp.coerceIn(1, 255))
        } else {
            VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        dispatch(effect)
    }

    private fun dispatch(effect: VibrationEffect) {
        val v = vibrator ?: return
        try {
            if (!v.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && touchAttributes != null) {
                v.vibrate(effect, touchAttributes)
            } else {
                v.vibrate(effect)
            }
        } catch (_: Exception) {
        }
    }
}
