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
    val transcriptMode: TranscriptMode = TranscriptMode.CLEAN,
    val language: LanguageOption = LanguageOption.AUTO,
    val autoSwitchBack: Boolean = true,
    val idleUnloadTimeoutSec: Int = DEFAULT_IDLE_TIMEOUT_SEC
) {
    companion object {
        const val DEFAULT_IDLE_TIMEOUT_SEC = 120
        val IDLE_TIMEOUT_OPTIONS_SEC = listOf(30, 60, 120, 300, 600)
    }
}
