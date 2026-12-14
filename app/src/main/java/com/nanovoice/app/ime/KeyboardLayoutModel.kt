package com.nanovoice.app.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo

enum class KeyboardPage {
    QWERTY,
    SYMBOLS_1,
    SYMBOLS_2,
    NUMPAD,
    PHONE_PAD,
    NUMPAD_DATETIME;

    val isNumpad: Boolean
        get() = this == NUMPAD || this == PHONE_PAD || this == NUMPAD_DATETIME
}

enum class ShiftState {
    OFF,
    SHIFTED,
    CAPS_LOCK
}

enum class KeyCode {
    CHAR,
    SHIFT,
    BACKSPACE,
    SPACE,
    ENTER,
    SWITCH_SYMBOLS_1,
    SWITCH_SYMBOLS_2,
    SWITCH_ABC,
    EMOJI,
    COMMA,
    PERIOD
}

enum class EnterAction {
    NEWLINE,
    SEND,
    SEARCH,
    GO,
    DONE,
    NEXT;

    companion object {
        fun fromEditorInfo(info: EditorInfo?): EnterAction {
            if (info == null) return NEWLINE
            val opts = info.imeOptions
            if ((opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return NEWLINE
            return when (opts and EditorInfo.IME_MASK_ACTION) {
                EditorInfo.IME_ACTION_SEND -> SEND
                EditorInfo.IME_ACTION_SEARCH -> SEARCH
                EditorInfo.IME_ACTION_GO -> GO
                EditorInfo.IME_ACTION_DONE -> DONE
                EditorInfo.IME_ACTION_NEXT -> NEXT
                else -> NEWLINE
            }
        }
    }
}

data class KeySpec(
    val code: KeyCode,
    val primaryLabel: String,
    val secondaryLabel: String? = null,
    val hintTopLabel: String? = null,
    val weight: Float = 1f,
    val isModifier: Boolean = false,
    val popupChoices: List<String>? = null,
    val popupDefaultIndex: Int = 0
)

/**
 * Exact Microsoft SwiftKey key rows and long-press mappings.
 */
object KeyboardLayoutModel {

    val SWIFTKEY_PUNCT_POPUP = listOf("!", ",", ".", "?")

    private val numberRowKeys: List<KeySpec> = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        .map { KeySpec(KeyCode.CHAR, it) }

    // Row 1: q w e r t y u i o p with SwiftKey secondary symbols @ # $ % & - + ( ) /
    private val qwertyRow1: List<KeySpec> = listOf(
        KeySpec(KeyCode.CHAR, "q", secondaryLabel = "@"),
        KeySpec(KeyCode.CHAR, "w", secondaryLabel = "#"),
        KeySpec(KeyCode.CHAR, "e", secondaryLabel = "$"),
        KeySpec(KeyCode.CHAR, "r", secondaryLabel = "%"),
        KeySpec(KeyCode.CHAR, "t", secondaryLabel = "&"),
        KeySpec(KeyCode.CHAR, "y", secondaryLabel = "-"),
        KeySpec(KeyCode.CHAR, "u", secondaryLabel = "+"),
        KeySpec(KeyCode.CHAR, "i", secondaryLabel = "("),
        KeySpec(KeyCode.CHAR, "o", secondaryLabel = ")"),
        KeySpec(KeyCode.CHAR, "p", secondaryLabel = "/")
    )

    // Row 2: a s d f g h j k l (indented 0.5 key on left & right just like SwiftKey)
    private val qwertyRow2: List<KeySpec> = listOf(
        KeySpec(KeyCode.CHAR, "a", secondaryLabel = "*"),
        KeySpec(KeyCode.CHAR, "s", secondaryLabel = "\""),
        KeySpec(KeyCode.CHAR, "d", secondaryLabel = "'"),
        KeySpec(KeyCode.CHAR, "f", secondaryLabel = ":"),
        KeySpec(KeyCode.CHAR, "g", secondaryLabel = ";"),
        KeySpec(KeyCode.CHAR, "h", secondaryLabel = "!"),
        KeySpec(KeyCode.CHAR, "j", secondaryLabel = "?"),
        KeySpec(KeyCode.CHAR, "k", secondaryLabel = "_"),
        KeySpec(KeyCode.CHAR, "l", secondaryLabel = "=")
    )

    // Row 3: [Shift] z x c v b n m [Backspace]
    private val qwertyRow3: List<KeySpec> = listOf(
        KeySpec(KeyCode.SHIFT, "", weight = 1.5f, isModifier = true),
        KeySpec(KeyCode.CHAR, "z", secondaryLabel = "~"),
        KeySpec(KeyCode.CHAR, "x", secondaryLabel = "`"),
        KeySpec(KeyCode.CHAR, "c", secondaryLabel = "^"),
        KeySpec(KeyCode.CHAR, "v", secondaryLabel = "\\"),
        KeySpec(KeyCode.CHAR, "b", secondaryLabel = "["),
        KeySpec(KeyCode.CHAR, "n", secondaryLabel = "]"),
        KeySpec(KeyCode.CHAR, "m", secondaryLabel = "<"),
        KeySpec(KeyCode.BACKSPACE, "", weight = 1.5f, isModifier = true)
    )

    private fun bottomRow(leftSwitchCode: KeyCode, leftSwitchLabel: String): List<KeySpec> = listOf(
        KeySpec(leftSwitchCode, leftSwitchLabel, weight = 1.15f, isModifier = true),
        KeySpec(KeyCode.EMOJI, "", weight = 1.0f, isModifier = true),
        KeySpec(
            code = KeyCode.COMMA,
            primaryLabel = ",",
            weight = 0.95f,
            isModifier = true,
            popupChoices = SWIFTKEY_PUNCT_POPUP,
            popupDefaultIndex = 1 // ',' default highlighted
        ),
        KeySpec(KeyCode.SPACE, "", weight = 4.15f, isModifier = false),
        KeySpec(
            code = KeyCode.PERIOD,
            primaryLabel = ".",
            hintTopLabel = "!?",
            weight = 1.15f,
            isModifier = true,
            popupChoices = SWIFTKEY_PUNCT_POPUP,
            popupDefaultIndex = 2 // '.' default highlighted (matches SwiftKey screenshot!)
        ),
        KeySpec(KeyCode.ENTER, "", weight = 1.60f, isModifier = true)
    )

    private val symbols1Row1 = listOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/")
        .map { KeySpec(KeyCode.CHAR, it) }
    private val symbols1Row2 = listOf("*", "\"", "'", ":", ";", "!", "?", "%", "=")
        .map { KeySpec(KeyCode.CHAR, it) }
    private val symbols1Row3: List<KeySpec> = listOf(
        KeySpec(KeyCode.SWITCH_SYMBOLS_2, "=\\<", weight = 1.5f, isModifier = true),
        KeySpec(KeyCode.CHAR, "~"),
        KeySpec(KeyCode.CHAR, "`"),
        KeySpec(KeyCode.CHAR, "|"),
        KeySpec(KeyCode.CHAR, "["),
        KeySpec(KeyCode.CHAR, "]"),
        KeySpec(KeyCode.CHAR, "<"),
        KeySpec(KeyCode.CHAR, ">"),
        KeySpec(KeyCode.BACKSPACE, "", weight = 1.5f, isModifier = true)
    )

    private val symbols2Row1 = listOf("~", "`", "|", "•", "√", "π", "÷", "×", "§", "Δ")
        .map { KeySpec(KeyCode.CHAR, it) }
    private val symbols2Row2 = listOf("£", "¢", "€", "¥", "^", "°", "=", "{", "}")
        .map { KeySpec(KeyCode.CHAR, it) }
    private val symbols2Row3: List<KeySpec> = listOf(
        KeySpec(KeyCode.SWITCH_SYMBOLS_1, "123", weight = 1.5f, isModifier = true),
        KeySpec(KeyCode.CHAR, "\\"),
        KeySpec(KeyCode.CHAR, "©"),
        KeySpec(KeyCode.CHAR, "®"),
        KeySpec(KeyCode.CHAR, "™"),
        KeySpec(KeyCode.CHAR, "✓"),
        KeySpec(KeyCode.CHAR, "«"),
        KeySpec(KeyCode.CHAR, "»"),
        KeySpec(KeyCode.BACKSPACE, "", weight = 1.5f, isModifier = true)
    )

    private val numpadRow3: List<KeySpec> = listOf(
        KeySpec(KeyCode.CHAR, "7", weight = 1.25f),
        KeySpec(KeyCode.CHAR, "8", weight = 1.25f),
        KeySpec(KeyCode.CHAR, "9", weight = 1.25f),
        KeySpec(KeyCode.BACKSPACE, "", weight = 0.95f, isModifier = true)
    )

    private fun buildNumpadRows(inputType: Int): List<List<KeySpec>> {
        val isSigned = (inputType and InputType.TYPE_NUMBER_FLAG_SIGNED) != 0
        val isDecimal = (inputType and InputType.TYPE_NUMBER_FLAG_DECIMAL) != 0
        val topRightKey = KeySpec(
            code = KeyCode.CHAR,
            primaryLabel = "-",
            secondaryLabel = "+",
            weight = 0.95f,
            isModifier = true
        )
        val bottomRightDigitKey = if (isSigned && !isDecimal) {
            KeySpec(
                code = KeyCode.CHAR,
                primaryLabel = ".",
                secondaryLabel = ",",
                weight = 1.25f,
                popupChoices = listOf(".", ",", "-", "+"),
                popupDefaultIndex = 0
            )
        } else {
            KeySpec(
                code = KeyCode.CHAR,
                primaryLabel = ".",
                secondaryLabel = ",",
                weight = 1.25f,
                popupChoices = listOf(".", ",", "/", "-"),
                popupDefaultIndex = 0
            )
        }
        return listOf(
            listOf(
                KeySpec(KeyCode.CHAR, "1", weight = 1.25f),
                KeySpec(KeyCode.CHAR, "2", weight = 1.25f),
                KeySpec(KeyCode.CHAR, "3", weight = 1.25f),
                topRightKey
            ),
            listOf(
                KeySpec(KeyCode.CHAR, "4", weight = 1.25f),
                KeySpec(KeyCode.CHAR, "5", weight = 1.25f),
                KeySpec(KeyCode.CHAR, "6", weight = 1.25f),
                KeySpec(KeyCode.SPACE, "", weight = 0.95f, isModifier = true)
            ),
            numpadRow3,
            listOf(
                KeySpec(KeyCode.SWITCH_ABC, "ABC", weight = 1.25f, isModifier = true),
                KeySpec(KeyCode.CHAR, "0", secondaryLabel = "+", weight = 1.25f),
                bottomRightDigitKey,
                KeySpec(KeyCode.ENTER, "", weight = 0.95f, isModifier = true)
            )
        )
    }

    private val phonePadRows: List<List<KeySpec>> = listOf(
        listOf(
            KeySpec(KeyCode.CHAR, "1", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "2", hintTopLabel = "ABC", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "3", hintTopLabel = "DEF", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "+", secondaryLabel = "-", weight = 0.95f, isModifier = true)
        ),
        listOf(
            KeySpec(KeyCode.CHAR, "4", hintTopLabel = "GHI", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "5", hintTopLabel = "JKL", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "6", hintTopLabel = "MNO", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "*", secondaryLabel = "(", weight = 0.95f, isModifier = true)
        ),
        listOf(
            KeySpec(KeyCode.CHAR, "7", hintTopLabel = "PQRS", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "8", hintTopLabel = "TUV", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "9", hintTopLabel = "WXYZ", weight = 1.25f),
            KeySpec(KeyCode.BACKSPACE, "", weight = 0.95f, isModifier = true)
        ),
        listOf(
            KeySpec(KeyCode.SWITCH_ABC, "ABC", weight = 1.25f, isModifier = true),
            KeySpec(KeyCode.CHAR, "0", secondaryLabel = "+", weight = 1.25f),
            KeySpec(
                code = KeyCode.CHAR,
                primaryLabel = "#",
                secondaryLabel = ",",
                weight = 1.25f,
                popupChoices = listOf("*", "#", "+", "-", "(", ")"),
                popupDefaultIndex = 1
            ),
            KeySpec(KeyCode.ENTER, "", weight = 0.95f, isModifier = true)
        )
    )

    private val datetimePadRows: List<List<KeySpec>> = listOf(
        listOf(
            KeySpec(KeyCode.CHAR, "1", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "2", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "3", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "/", secondaryLabel = "-", weight = 0.95f, isModifier = true)
        ),
        listOf(
            KeySpec(KeyCode.CHAR, "4", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "5", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "6", weight = 1.25f),
            KeySpec(KeyCode.CHAR, ":", secondaryLabel = " ", weight = 0.95f, isModifier = true)
        ),
        numpadRow3,
        listOf(
            KeySpec(KeyCode.SWITCH_ABC, "ABC", weight = 1.25f, isModifier = true),
            KeySpec(KeyCode.CHAR, "0", weight = 1.25f),
            KeySpec(KeyCode.CHAR, "-", secondaryLabel = ".", weight = 1.25f),
            KeySpec(KeyCode.ENTER, "", weight = 0.95f, isModifier = true)
        )
    )

    fun defaultPageForEditorInfo(info: EditorInfo?): KeyboardPage =
        defaultPageForInputType(info?.inputType ?: InputType.TYPE_CLASS_TEXT)

    fun defaultPageForInputType(inputType: Int): KeyboardPage {
        return when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER -> KeyboardPage.NUMPAD
            InputType.TYPE_CLASS_PHONE -> KeyboardPage.PHONE_PAD
            InputType.TYPE_CLASS_DATETIME -> KeyboardPage.NUMPAD_DATETIME
            else -> KeyboardPage.QWERTY
        }
    }

    fun buildRows(page: KeyboardPage, showNumberRow: Boolean, inputType: Int = 0): List<List<KeySpec>> {
        val rows = ArrayList<List<KeySpec>>(5)
        when (page) {
            KeyboardPage.QWERTY -> {
                if (showNumberRow) rows.add(numberRowKeys)
                rows.add(qwertyRow1)
                rows.add(qwertyRow2)
                rows.add(qwertyRow3)
                rows.add(bottomRow(KeyCode.SWITCH_SYMBOLS_1, "123"))
            }
            KeyboardPage.SYMBOLS_1 -> {
                rows.add(numberRowKeys)
                rows.add(symbols1Row1)
                rows.add(symbols1Row2)
                rows.add(symbols1Row3)
                rows.add(bottomRow(KeyCode.SWITCH_ABC, "ABC"))
            }
            KeyboardPage.SYMBOLS_2 -> {
                rows.add(numberRowKeys)
                rows.add(symbols2Row1)
                rows.add(symbols2Row2)
                rows.add(symbols2Row3)
                rows.add(bottomRow(KeyCode.SWITCH_ABC, "ABC"))
            }
            KeyboardPage.NUMPAD -> rows.addAll(buildNumpadRows(inputType))
            KeyboardPage.PHONE_PAD -> rows.addAll(phonePadRows)
            KeyboardPage.NUMPAD_DATETIME -> rows.addAll(datetimePadRows)
        }
        return rows
    }
}
