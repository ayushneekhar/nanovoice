package com.nanovoice.app.ime

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NumpadLayoutTest {

    @Test
    fun `maps numeric PIN phone and datetime input types to dedicated numpad pages`() {
        // Standard number & PIN password fields -> NUMPAD
        assertEquals(
            KeyboardPage.NUMPAD,
            KeyboardLayoutModel.defaultPageForInputType(InputType.TYPE_CLASS_NUMBER)
        )
        assertEquals(
            KeyboardPage.NUMPAD,
            KeyboardLayoutModel.defaultPageForInputType(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            )
        )
        assertEquals(
            KeyboardPage.NUMPAD,
            KeyboardLayoutModel.defaultPageForInputType(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            )
        )
        assertEquals(
            KeyboardPage.NUMPAD,
            KeyboardLayoutModel.defaultPageForInputType(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            )
        )

        // Phone -> PHONE_PAD
        assertEquals(
            KeyboardPage.PHONE_PAD,
            KeyboardLayoutModel.defaultPageForInputType(InputType.TYPE_CLASS_PHONE)
        )

        // Date/Time -> NUMPAD_DATETIME
        assertEquals(
            KeyboardPage.NUMPAD_DATETIME,
            KeyboardLayoutModel.defaultPageForInputType(InputType.TYPE_CLASS_DATETIME)
        )
        assertEquals(
            KeyboardPage.NUMPAD_DATETIME,
            KeyboardLayoutModel.defaultPageForInputType(
                InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE
            )
        )

        // Text, Email, Password, Null -> QWERTY
        assertEquals(
            KeyboardPage.QWERTY,
            KeyboardLayoutModel.defaultPageForInputType(InputType.TYPE_CLASS_TEXT)
        )
        assertEquals(
            KeyboardPage.QWERTY,
            KeyboardLayoutModel.defaultPageForInputType(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            )
        )
        assertEquals(
            KeyboardPage.QWERTY,
            KeyboardLayoutModel.defaultPageForInputType(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            )
        )
        assertEquals(
            KeyboardPage.QWERTY,
            KeyboardLayoutModel.defaultPageForInputType(InputType.TYPE_NULL)
        )
    }

    @Test
    fun `numpad phone and datetime layouts have aligned 4x4 grid with digits backspace enter and ABC escape`() {
        val pages = listOf(
            KeyboardPage.NUMPAD to (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD),
            KeyboardPage.NUMPAD to (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED),
            KeyboardPage.PHONE_PAD to InputType.TYPE_CLASS_PHONE,
            KeyboardPage.NUMPAD_DATETIME to InputType.TYPE_CLASS_DATETIME
        )

        for ((page, inputType) in pages) {
            assertTrue("$page must report isNumpad=true", page.isNumpad)
            val rows = KeyboardLayoutModel.buildRows(page, showNumberRow = true, inputType = inputType)
            assertEquals("$page must have 4 rows", 4, rows.size)

            val expectedWeight = rows.first().sumOf { it.weight.toDouble() }
            for (row in rows) {
                assertEquals("$page each row must have 4 aligned columns", 4, row.size)
                assertEquals(
                    "$page rows must share equal total weight for vertical column alignment",
                    expectedWeight,
                    row.sumOf { it.weight.toDouble() },
                    0.001
                )
            }

            val allKeys = rows.flatten()
            for (digit in '0'..'9') {
                assertTrue(
                    "$page missing digit $digit",
                    allKeys.any { it.code == KeyCode.CHAR && it.primaryLabel == digit.toString() }
                )
            }
            assertTrue("$page missing Backspace", allKeys.any { it.code == KeyCode.BACKSPACE })
            assertTrue("$page missing Enter", allKeys.any { it.code == KeyCode.ENTER })
            assertTrue(
                "$page missing ABC toggle to switch to QWERTY",
                allKeys.any { it.code == KeyCode.SWITCH_ABC && it.primaryLabel == "ABC" }
            )
        }
    }

    @Test
    fun `phone and datetime pads include contextual punctuation keys`() {
        val phoneKeys = KeyboardLayoutModel.buildRows(KeyboardPage.PHONE_PAD, showNumberRow = true)
            .flatten()
            .filter { it.code == KeyCode.CHAR }
            .map { it.primaryLabel }
            .toSet()
        assertTrue(phoneKeys.contains("+"))
        assertTrue(phoneKeys.contains("*"))
        assertTrue(phoneKeys.contains("#"))

        val dtKeys = KeyboardLayoutModel.buildRows(KeyboardPage.NUMPAD_DATETIME, showNumberRow = true)
            .flatten()
            .filter { it.code == KeyCode.CHAR }
            .map { it.primaryLabel }
            .toSet()
        assertTrue(dtKeys.contains("/"))
        assertTrue(dtKeys.contains(":"))
        assertTrue(dtKeys.contains("-"))
    }

    @Test
    fun `field input policy distinguishes numeric PIN password from text password`() {
        val pinPolicy = FieldInputPolicy.fromInputType(
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        )
        assertTrue(pinPolicy.isPasswordField)
        assertTrue(pinPolicy.isNumericPasswordField)
        assertFalse(pinPolicy.isTextPasswordField)
        assertFalse(pinPolicy.allowLearning)

        val textPwdPolicy = FieldInputPolicy.fromInputType(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        assertTrue(textPwdPolicy.isPasswordField)
        assertTrue(textPwdPolicy.isTextPasswordField)
        assertFalse(textPwdPolicy.isNumericPasswordField)
        assertFalse(textPwdPolicy.allowLearning)
    }
}
