package com.nanovoice.app.training

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * Result of scrubbing a text payload with [SecretRedactor].
 */
data class RedactionResult(
    val text: String,
    val wasRedacted: Boolean
)

/**
 * Pure-Kotlin privacy guard that determines whether an active input field MUST be completely
 * excluded from training data logging (typing AND voice).
 *
 * Fail-closed design:
 * - Null [EditorInfo] is treated as sensitive (never log when editor metadata is unavailable).
 * - Blocks all Android password / visible-password / web-password / numeric-password fields.
 * - Blocks any field with [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING] (incognito/private).
 * - Blocks known password managers and 2FA/authenticator apps by package name.
 * - Blocks PIN / OTP / credit-card / CVV / seed-phrase fields detected via field metadata,
 *   hint text, label, privateImeOptions, or autofill hints (using word-boundary tokenization
 *   to avoid false positives like "opinion" or "laptop").
 */
object SensitiveFieldGuard {

    private val BLOCKED_PACKAGES_EXACT = setOf(
        // Bitwarden
        "com.x8bit.bitwarden",
        "com.bitwarden.authenticator",
        "com.bitwarden.passwordless",
        // 1Password
        "com.agilebits.onepassword",
        "com.onepassword.android",
        // Google Authenticator & Authy
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "com.twilio.authy",
        // Other major password managers & 2FA authenticators
        "com.beemdevelopment.aegis",
        "com.twofasapp",
        "io.ente.auth",
        "com.azure.authenticator",
        "com.duosecurity.duomobile",
        "com.yubico.yubioath",
        "proton.android.pass",
        "com.dashlane",
        "com.lastpass.lpandroid",
        "io.enpass.app",
        "com.nordpass.android.app.password.manager",
        "com.callpod.android_apps.keeper",
        "com.siber.roboform",
        "org.keepassxc.android",
        "com.kunzisoft.keepass.free",
        "com.kunzisoft.keepass.libre",
        "com.kunzisoft.keepass.pro",
        "keepass2android.keepass2android",
        "keepass2android.keepass2android_nonet"
    )

    private val BLOCKED_PACKAGE_PREFIXES = listOf(
        "com.x8bit.bitwarden.",
        "com.bitwarden.",
        "com.agilebits.onepassword",
        "com.onepassword.",
        "com.kunzisoft.keepass.",
        "keepass2android.",
        "com.nordpass.",
        "proton.android.pass."
    )

    private val SENSITIVE_SINGLE_TOKENS = setOf(
        "password",
        "passwd",
        "passcode",
        "passphrase",
        "pwd",
        "pin",
        "mpin",
        "upipin",
        "pinpad",
        "otp",
        "totp",
        "hotp",
        "2fa",
        "mfa",
        "cvv",
        "cvv2",
        "cvc",
        "cvc2",
        "cvn",
        "csc",
        "iban",
        "ssn",
        "ccnum",
        "ccnumber",
        "cccsc",
        "ccexp",
        "creditcard",
        "debitcard",
        "cardnumber",
        "secretkey",
        "privatekey",
        "apikey",
        "seedphrase",
        "incognito"
    )

    private val SENSITIVE_BIGRAMS = setOf(
        "credit card",
        "debit card",
        "card number",
        "card no",
        "card code",
        "security code",
        "verification code",
        "one time",
        "onetime code",
        "auth code",
        "login code",
        "access code",
        "confirmation code",
        "sms code",
        "bank account",
        "account number",
        "routing number",
        "expiry date",
        "expiration date",
        "seed phrase",
        "recovery phrase",
        "recovery key",
        "private key",
        "secret key",
        "api key",
        "access token",
        "bearer token",
        "upi pin",
        "atm pin",
        "enter pin",
        "enter otp",
        "cc number",
        "cc csc",
        "cc exp",
        "cc cvc",
        "cc cvv",
        "no personalized"
    )

    fun isSensitive(editorInfo: EditorInfo?): Boolean {
        if (editorInfo == null) return true
        return isSensitiveField(
            inputType = editorInfo.inputType,
            imeOptions = editorInfo.imeOptions,
            packageName = editorInfo.packageName,
            fieldName = editorInfo.fieldName,
            hintText = editorInfo.hintText,
            label = editorInfo.label,
            privateImeOptions = editorInfo.privateImeOptions
        )
    }

    /**
     * Pure-Kotlin field sensitivity check testable without Android framework [EditorInfo].
     */
    fun isSensitiveField(
        inputType: Int,
        imeOptions: Int = 0,
        packageName: String? = null,
        fieldName: String? = null,
        hintText: CharSequence? = null,
        label: CharSequence? = null,
        privateImeOptions: String? = null,
        autofillHints: List<String> = emptyList()
    ): Boolean {
        if (isPasswordInputType(inputType)) return true
        if (hasNoPersonalizedLearning(imeOptions)) return true
        if (isPasswordOrAuthPackage(packageName)) return true
        if (hasSensitiveMetadata(fieldName, hintText, label, privateImeOptions, autofillHints)) {
            return true
        }
        return false
    }

    fun isPasswordInputType(inputType: Int): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val isTextPassword = cls == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            )
        val isNumericPassword = cls == InputType.TYPE_CLASS_NUMBER &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        return isTextPassword || isNumericPassword
    }

    fun hasNoPersonalizedLearning(imeOptions: Int): Boolean =
        (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0

    fun isPasswordOrAuthPackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase()?.ifEmpty { null } ?: return false
        if (pkg in BLOCKED_PACKAGES_EXACT) return true
        return BLOCKED_PACKAGE_PREFIXES.any { pkg.startsWith(it) }
    }

    fun hasSensitiveMetadata(
        fieldName: String? = null,
        hintText: CharSequence? = null,
        label: CharSequence? = null,
        privateImeOptions: String? = null,
        autofillHints: List<String> = emptyList()
    ): Boolean {
        if (checkTextMetadata(fieldName)) return true
        if (checkTextMetadata(hintText?.toString())) return true
        if (checkTextMetadata(label?.toString())) return true
        if (checkTextMetadata(privateImeOptions)) return true
        for (hint in autofillHints) {
            if (checkTextMetadata(hint)) return true
        }
        return false
    }

    private fun checkTextMetadata(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val tokens = tokenizeIdentifierOrProse(raw)
        if (tokens.isEmpty()) return false
        for (tok in tokens) {
            if (tok in SENSITIVE_SINGLE_TOKENS) return true
        }
        for (i in 0 until tokens.size - 1) {
            val bigram = "${tokens[i]} ${tokens[i + 1]}"
            if (bigram in SENSITIVE_BIGRAMS) return true
        }
        return false
    }

    /**
     * Splits camelCase, snake_case, kebab-case, and whitespace/punctuation text into lowercase
     * alphanumeric tokens (e.g. `"creditCardNumber"` -> `["credit", "card", "number"]`,
     * `"cc-csc"` -> `["cc", "csc"]`, `"2FA code"` -> `["2fa", "code"]`).
     */
    internal fun tokenizeIdentifierOrProse(input: String): List<String> {
        val out = ArrayList<String>(8)
        val cur = StringBuilder(16)

        fun flush() {
            if (cur.isNotEmpty()) {
                out.add(cur.toString().lowercase())
                cur.setLength(0)
            }
        }

        for (i in input.indices) {
            val c = input[i]
            if (!c.isLetterOrDigit()) {
                flush()
                continue
            }
            if (cur.isNotEmpty()) {
                val prev = cur[cur.length - 1]
                // Split camelCase boundary: lower -> Upper, or acronym -> TitleWord (e.g. OTPCode -> otp, code)
                val lowerToUpper = prev.isLowerCase() && c.isUpperCase()
                val acronymToWord = prev.isUpperCase() && c.isUpperCase() &&
                    i + 1 < input.length && input[i + 1].isLowerCase()
                if (lowerToUpper || acronymToWord) {
                    flush()
                }
            }
            cur.append(c)
        }
        flush()
        return out
    }
}

/**
 * Pure-Kotlin regex redactor that scrubs obvious secrets from any logged text payload even inside
 * ordinary text fields (standalone 4–8 digit OTP/PIN codes, 13–19 digit payment card numbers,
 * `sk-`/`ghp_`/JWT/Bearer-style API tokens).
 */
object SecretRedactor {

    const val TOKEN_PLACEHOLDER = "[REDACTED_TOKEN]"
    const val CARD_PLACEHOLDER = "[REDACTED_CARD]"
    const val OTP_PLACEHOLDER = "[REDACTED_OTP]"

    private val AUTH_HEADER_REGEX = Regex(
        """(?i)\b(Bearer|Basic|Token)\s+[A-Za-z0-9._~+/=-]{8,}"""
    )

    private val JWT_REGEX = Regex(
        """\beyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{6,}\b"""
    )

    private val PREFIXED_TOKEN_REGEX = Regex(
        """\b(?:(?:sk|pk)_(?:live|test)_[A-Za-z0-9_-]{8,}|sk-(?:proj-|ant-|svcacct-|admin-)?[A-Za-z0-9_-]{8,}|gh[pousr]_[A-Za-z0-9_]{8,}|github_pat_[A-Za-z0-9_]{10,}|AIza[0-9A-Za-z_-]{20,}|AKIA[0-9A-Z]{16}|xox[baprs]-[A-Za-z0-9-]{10,}|glpat-[A-Za-z0-9_-]{12,}|hf_[A-Za-z0-9]{12,})\b"""
    )

    // Matches 13-19 digit card numbers, contiguous or formatted as 4-4-4-4 / 4-6-5 / 4-4-4-3 etc.
    private val CARD_GROUPED_REGEX = Regex(
        """(?<![A-Za-z0-9])(?:\d{4}[ -]\d{6}[ -]\d{5}|(?:\d{4}[ -]){2,3}\d{3,7}|\d{13,19})(?![A-Za-z0-9])"""
    )

    // Standalone 4-8 digit numeric codes (protects decimals like 1234.56 and 10+ digit numbers)
    private val STANDALONE_OTP_REGEX = Regex(
        """(?<!\d\.)(?<![A-Za-z0-9])\d{4,8}(?!\.\d)(?![A-Za-z0-9])"""
    )

    fun redact(input: String): RedactionResult {
        if (input.isEmpty()) return RedactionResult(input, wasRedacted = false)

        var current = input
        var changed = false

        val afterAuth = AUTH_HEADER_REGEX.replace(current) { match ->
            changed = true
            "${match.groupValues[1]} $TOKEN_PLACEHOLDER"
        }
        current = afterAuth

        val afterJwt = JWT_REGEX.replace(current) {
            changed = true
            TOKEN_PLACEHOLDER
        }
        current = afterJwt

        val afterPrefixed = PREFIXED_TOKEN_REGEX.replace(current) {
            changed = true
            TOKEN_PLACEHOLDER
        }
        current = afterPrefixed

        val afterCard = CARD_GROUPED_REGEX.replace(current) { match ->
            val digitCount = match.value.count { it.isDigit() }
            if (digitCount in 13..19) {
                changed = true
                CARD_PLACEHOLDER
            } else {
                match.value
            }
        }
        current = afterCard

        val afterOtp = STANDALONE_OTP_REGEX.replace(current) {
            changed = true
            OTP_PLACEHOLDER
        }
        current = afterOtp

        return RedactionResult(text = current, wasRedacted = changed)
    }

    fun redactString(input: String): String = redact(input).text

    fun containsSensitiveSecret(input: String): Boolean = redact(input).wasRedacted
}
