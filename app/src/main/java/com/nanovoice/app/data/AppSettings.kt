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

data class AppSettings(
    // Voice / ASR settings
    val transcriptMode: TranscriptMode = TranscriptMode.CLEAN,
    val language: LanguageOption = LanguageOption.AUTO,
    val liveStreamingDictation: Boolean = true,
    val autoSwitchBack: Boolean = false,
    val idleUnloadTimeoutSec: Int = DEFAULT_IDLE_TIMEOUT_SEC,

    // Typing, Predictions & Hinglish
    val autocorrectEnabled: Boolean = true,
    val predictionsEnabled: Boolean = true,
    val hinglishEnabled: Boolean = true,
    val autoCapitalization: Boolean = true,
    val doubleSpacePeriod: Boolean = true,
    val swipeToTypeEnabled: Boolean = true,

    // SwiftKey Layout, Gestures & Haptics
    val showNumberRow: Boolean = true,
    val showKeyPreviewPopup: Boolean = true,
    val longPressDelayMs: Int = DEFAULT_LONG_PRESS_MS,
    val hapticEnabled: Boolean = true,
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

        const val MIN_HAPTIC_DURATION_MS = 4
        const val MAX_HAPTIC_DURATION_MS = 35
        const val DEFAULT_HAPTIC_DURATION_MS = 12

        const val MIN_HAPTIC_AMPLITUDE = 40
        const val MAX_HAPTIC_AMPLITUDE = 255
        const val DEFAULT_HAPTIC_AMPLITUDE = 185
    }
}
