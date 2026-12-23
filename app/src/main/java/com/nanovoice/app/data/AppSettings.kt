package com.nanovoice.app.data

enum class TranscriptMode(val key: String, val label: String) {
    CLEAN("clean", "Clean"),
    VERBATIM("verbatim", "Verbatim");

    companion object {
        fun fromKey(key: String?): TranscriptMode =
            entries.firstOrNull { it.key == key } ?: CLEAN
    }
}

enum class LanguageOption(val code: String, val displayName: String, val shortLabel: String) {
    AUTO("auto", "Auto-detect", "AUTO"),
    AR("ar", "Arabic (العربية)", "AR"),
    DE("de", "German (Deutsch)", "DE"),
    EL("el", "Greek (Ελληνικά)", "EL"),
    EN("en", "English", "EN"),
    ES("es", "Spanish (Español)", "ES"),
    FR("fr", "French (Français)", "FR"),
    IT("it", "Italian (Italiano)", "IT"),
    JA("ja", "Japanese (日本語)", "JA"),
    KO("ko", "Korean (한국어)", "KO"),
    NL("nl", "Dutch (Nederlands)", "NL"),
    PL("pl", "Polish (Polski)", "PL"),
    PT("pt", "Portuguese (Português)", "PT"),
    VI("vi", "Vietnamese (Tiếng Việt)", "VI"),
    ZH("zh", "Chinese (中文)", "ZH");

    companion object {
        fun fromCode(code: String?): LanguageOption {
            if (code.isNullOrBlank()) return AUTO
            val normalized = code.trim().lowercase().substringBefore('-').substringBefore('_')
            return entries.firstOrNull { it.code == normalized } ?: AUTO
        }
    }
}

enum class HapticStyle(val key: String, val label: String, val description: String) {
    SHARP_CLICK("sharp_click", "Sharp Click", "Hardware LRA PRIMITIVE_CLICK (crisp tuk-tuk)"),
    CRISP_TICK("crisp_tick", "Crisp Tick", "Lighter hardware PRIMITIVE_TICK snap"),
    HEAVY_CLICK("heavy_click", "Heavy Click", "Firm predefined EFFECT_HEAVY_CLICK"),
    SYSTEM_KEY_TAP("system_key_tap", "System Tap", "Native Android KEYBOARD_TAP feedback"),
    ULTRA_SHORT_PULSE("ultra_short_pulse", "Ultra-Short", "Max-amplitude 3–8 ms sharp impulse");

    companion object {
        fun fromKey(key: String?): HapticStyle =
            entries.firstOrNull { it.key == key } ?: SHARP_CLICK
    }
}

enum class KeyboardAlignment(val key: String, val label: String) {
    LEFT("left", "Left"),
    CENTER("center", "Center"),
    RIGHT("right", "Right");

    companion object {
        fun fromKey(key: String?): KeyboardAlignment =
            entries.firstOrNull { it.key == key } ?: CENTER
    }
}

data class AppSettings(
    // Voice / ASR settings
    val transcriptMode: TranscriptMode = TranscriptMode.CLEAN,
    val language: LanguageOption = LanguageOption.AUTO,
    val liveStreamingDictation: Boolean = true,
    val voiceCommandsEnabled: Boolean = true,
    val vocabBiasingEnabled: Boolean = true,
    val normalizeNumbers: Boolean = true,
    val pauseMediaOnDictation: Boolean = true,
    val autoSwitchBack: Boolean = false,
    val idleUnloadTimeoutSec: Int = DEFAULT_IDLE_TIMEOUT_SEC,

    // Privacy & Fine-Tuning Data Logging
    val trainingLoggingEnabled: Boolean = true,

    // Typing, Predictions & Hinglish
    val autocorrectEnabled: Boolean = true,
    val predictionsEnabled: Boolean = true,
    val hinglishEnabled: Boolean = true,
    val autoCapitalization: Boolean = true,
    val autoSpaceAfterPunctuation: Boolean = true,
    val doubleSpacePeriod: Boolean = true,
    val swipeToTypeEnabled: Boolean = true,
    val adaptiveTouchCalibration: Boolean = true,
    val inlineMathEnabled: Boolean = true,

    // Clipboard, OTP & Screenshots
    val screenshotToClipboard: Boolean = true,
    val smsOtpAutoDetect: Boolean = true,
    val notificationOtpListenerEnabled: Boolean = true,

    // SwiftKey Layout, Size, Gestures & Haptics
    val showNumberRow: Boolean = true,
    val showKeyPreviewPopup: Boolean = true,
    val longPressDelayMs: Int = DEFAULT_LONG_PRESS_MS,
    val keyboardHeightPercent: Int = DEFAULT_KEYBOARD_HEIGHT_PERCENT,
    val keyboardWidthPercent: Int = DEFAULT_KEYBOARD_WIDTH_PERCENT,
    val keyboardAlignment: KeyboardAlignment = KeyboardAlignment.CENTER,

    val hapticEnabled: Boolean = true,
    val hapticStyle: HapticStyle = HapticStyle.SHARP_CLICK,
    val hapticScale: Float = DEFAULT_HAPTIC_SCALE,
    val hapticDurationMs: Int = DEFAULT_HAPTIC_DURATION_MS,
    val hapticAmplitude: Int = DEFAULT_HAPTIC_AMPLITUDE,
    val toolbarExpanded: Boolean = false
) {
    companion object {
        const val DEFAULT_IDLE_TIMEOUT_SEC = 120
        val IDLE_TIMEOUT_OPTIONS_SEC = listOf(30, 60, 120, 300, 600)

        const val MIN_LONG_PRESS_MS = 150
        const val MAX_LONG_PRESS_MS = 600
        const val DEFAULT_LONG_PRESS_MS = 280

        const val MIN_KEYBOARD_HEIGHT_PERCENT = 70
        const val MAX_KEYBOARD_HEIGHT_PERCENT = 120
        const val DEFAULT_KEYBOARD_HEIGHT_PERCENT = 88

        const val MIN_KEYBOARD_WIDTH_PERCENT = 75
        const val MAX_KEYBOARD_WIDTH_PERCENT = 100
        const val DEFAULT_KEYBOARD_WIDTH_PERCENT = 100

        const val MIN_HAPTIC_SCALE = 0.30f
        const val MAX_HAPTIC_SCALE = 1.00f
        const val DEFAULT_HAPTIC_SCALE = 0.85f

        const val MIN_HAPTIC_DURATION_MS = 3
        const val MAX_HAPTIC_DURATION_MS = 8
        const val DEFAULT_HAPTIC_DURATION_MS = 5

        const val MIN_HAPTIC_AMPLITUDE = 40
        const val MAX_HAPTIC_AMPLITUDE = 255
        const val DEFAULT_HAPTIC_AMPLITUDE = 255
    }
}
