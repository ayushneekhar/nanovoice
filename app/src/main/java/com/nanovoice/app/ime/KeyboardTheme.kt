package com.nanovoice.app.ime

/**
 * Exact SwiftKey-inspired dark OLED/charcoal color palette with NanoVoice mint accent.
 */
object KeyboardTheme {
    const val BG = 0xFF121212.toInt()
    const val TOP_BAR_BG = 0xFF121212.toInt()
    const val TOOLBAR_BG = 0xFF181818.toInt()
    const val DIVIDER = 0xFF282828.toInt()

    const val KEY_BG = 0xFF282828.toInt()
    const val KEY_BG_PRESSED = 0xFF3F3F3F.toInt()
    const val KEY_MOD_BG = 0xFF1E1E1E.toInt()
    const val KEY_MOD_BG_PRESSED = 0xFF343434.toInt()
    const val SPACE_BG = 0xFF282828.toInt()
    const val SPACE_BG_PRESSED = 0xFF3A3A3A.toInt()

    const val TEXT_PRIMARY = 0xFFF5F5F5.toInt()
    const val TEXT_SECONDARY = 0xFF9E9E9E.toInt()
    const val TEXT_HINT = 0xFF707070.toInt()
    const val TEXT_MUTED = 0xFF666666.toInt()

    const val ACCENT = 0xFF3DDC97.toInt()
    const val ACCENT_SOFT = 0x293DDC97
    const val ACCENT_BORDER = 0x663DDC97
    const val RECORDING_RED = 0xFFFF5C5C.toInt()
    const val RECORDING_SOFT = 0x29FF5C5C

    // Floating preview & SwiftKey 4-key punctuation popup
    const val POPUP_BG = 0xFF363636.toInt()
    const val POPUP_BORDER = 0xFF4A4A4A.toInt()
    const val POPUP_SELECTED_BG = 0xFF5A5A5A.toInt()
    const val POPUP_SHADOW = 0x99000000.toInt()

    // Panels (Clipboard, Emoji, Cursor)
    const val PANEL_CARD_BG = 0xFF1F1F1F.toInt()
    const val PANEL_CARD_PINNED_BG = 0xFF1B2922.toInt()
    const val PANEL_CARD_BORDER = 0xFF2E2E2E.toInt()
}
