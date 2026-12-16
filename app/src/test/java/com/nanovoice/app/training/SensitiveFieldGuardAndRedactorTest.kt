package com.nanovoice.app.training

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveFieldGuardAndRedactorTest {

    @Test
    fun `null EditorInfo fails closed as sensitive`() {
        assertTrue(SensitiveFieldGuard.isSensitive(null))
    }

    @Test
    fun `blocks all password and incognito input flags`() {
        val textPwd = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val visiblePwd = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        val webPwd = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        val numPwd = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val normalText = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL

        assertTrue(SensitiveFieldGuard.isSensitiveField(textPwd))
        assertTrue(SensitiveFieldGuard.isSensitiveField(visiblePwd))
        assertTrue(SensitiveFieldGuard.isSensitiveField(webPwd))
        assertTrue(SensitiveFieldGuard.isSensitiveField(numPwd))
        assertTrue(
            SensitiveFieldGuard.isSensitiveField(
                inputType = normalText,
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            )
        )
        assertFalse(SensitiveFieldGuard.isSensitiveField(normalText))
    }

    @Test
    fun `blocks password managers and 2FA authenticator apps`() {
        val normalText = InputType.TYPE_CLASS_TEXT
        val blockedPkgs = listOf(
            "com.x8bit.bitwarden",
            "com.bitwarden.authenticator",
            "com.agilebits.onepassword",
            "com.onepassword.android",
            "com.google.android.apps.authenticator2",
            "com.authy.authy",
            "com.beemdevelopment.aegis",
            "proton.android.pass",
            "com.kunzisoft.keepass.free"
        )
        for (pkg in blockedPkgs) {
            assertTrue(
                "Expected $pkg to be blocked",
                SensitiveFieldGuard.isSensitiveField(normalText, packageName = pkg)
            )
        }
        assertFalse(SensitiveFieldGuard.isSensitiveField(normalText, packageName = "com.whatsapp"))
        assertFalse(SensitiveFieldGuard.isSensitiveField(normalText, packageName = "org.telegram.messenger"))
    }

    @Test
    fun `blocks OTP PIN and credit card field hints without false positives on normal words`() {
        val normalText = InputType.TYPE_CLASS_TEXT

        assertTrue(SensitiveFieldGuard.isSensitiveField(normalText, hintText = "Enter 6-digit OTP"))
        assertTrue(SensitiveFieldGuard.isSensitiveField(normalText, hintText = "Enter UPI PIN"))
        assertTrue(SensitiveFieldGuard.isSensitiveField(normalText, fieldName = "creditCardNumber"))
        assertTrue(SensitiveFieldGuard.isSensitiveField(normalText, fieldName = "card_cvv"))
        assertTrue(SensitiveFieldGuard.isSensitiveField(normalText, hintText = "Verification code"))
        assertTrue(SensitiveFieldGuard.isSensitiveField(normalText, autofillHints = listOf("cc-csc")))
        assertTrue(SensitiveFieldGuard.isSensitiveField(normalText, label = "Security Code"))
        assertTrue(SensitiveFieldGuard.isSensitiveField(normalText, hintText = "Recovery phrase"))

        // Must NOT false-positive on innocent words containing 'pin', 'otp', or 'cc'
        assertFalse(SensitiveFieldGuard.isSensitiveField(normalText, hintText = "Share your opinion"))
        assertFalse(SensitiveFieldGuard.isSensitiveField(normalText, hintText = "Search laptop deals"))
        assertFalse(SensitiveFieldGuard.isSensitiveField(normalText, hintText = "Message"))
        assertFalse(SensitiveFieldGuard.isSensitiveField(normalText, fieldName = "cc_recipients"))
    }

    @Test
    fun `redacts OTP codes card numbers and API tokens while keeping normal prose`() {
        // Standalone 4-8 digit OTP / PIN codes
        assertEquals(SecretRedactor.OTP_PLACEHOLDER, SecretRedactor.redactString("482910"))
        assertEquals("Your OTP is ${SecretRedactor.OTP_PLACEHOLDER}.", SecretRedactor.redactString("Your OTP is 482910."))
        assertEquals("PIN: ${SecretRedactor.OTP_PLACEHOLDER}", SecretRedactor.redactString("PIN: 1234"))
        assertEquals("Code ${SecretRedactor.OTP_PLACEHOLDER} expires soon", SecretRedactor.redactString("Code 12345678 expires soon"))

        // 13-19 digit card numbers (contiguous and formatted)
        assertEquals("Card ${SecretRedactor.CARD_PLACEHOLDER}", SecretRedactor.redactString("Card 4111111111111111"))
        assertEquals("Card ${SecretRedactor.CARD_PLACEHOLDER}", SecretRedactor.redactString("Card 4111 1111 1111 1111"))
        assertEquals("Card ${SecretRedactor.CARD_PLACEHOLDER}", SecretRedactor.redactString("Card 4111-1111-1111-1111"))
        assertEquals("Amex ${SecretRedactor.CARD_PLACEHOLDER}", SecretRedactor.redactString("Amex 3782 822463 10005"))

        // API / Bearer / GitHub / JWT tokens
        assertEquals(
            "Key ${SecretRedactor.TOKEN_PLACEHOLDER}",
            SecretRedactor.redactString("Key sk-proj-abc123456789XYZ")
        )
        assertEquals(
            "PAT ${SecretRedactor.TOKEN_PLACEHOLDER}",
            SecretRedactor.redactString("PAT ghp_1234567890abcdef1234")
        )
        assertEquals(
            "Authorization: Bearer ${SecretRedactor.TOKEN_PLACEHOLDER}",
            SecretRedactor.redactString("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abc123def456")
        )

        // Normal prose, small numbers, decimals, and versions stay intact
        val clean = "Meet at 5 pm for v2.7.0 release — total is 1234.56 for 12 items"
        val cleanRes = SecretRedactor.redact(clean)
        assertFalse(cleanRes.wasRedacted)
        assertEquals(clean, cleanRes.text)
    }
}
