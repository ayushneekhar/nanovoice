package com.nanovoice.app.keyboard.clipboard

/**
 * Pure-Kotlin OTP / verification-code extractor for incoming SMS messages, multi-line/stacked
 * notifications, and notification quick-copy action chips (e.g. Google Messages "Copy 925041").
 *
 * Strictly rejects false positives such as currency amounts (`INR 1412.00`), card/account last-4
 * digits (`ending with 4167`, `xx4167`), dates (`14/12/26`), toll-free/phone numbers
 * (`18002673456`, `+914065118002`), and ordinary non-OTP transaction alerts.
 */
object OtpCodeExtractor {

    private val OTP_KEYWORD_REGEX = Regex(
        "(?i)\\b(?:otp|one[- ]?time\\s*(?:password|passcode|pin|code)|" +
            "verification\\s*code|verify\\s*code|security\\s*code|login\\s*code|" +
            "auth(?:entication)?\\s*code|confirm(?:ation)?\\s*code|passcode|" +
            "secret\\s*code|access\\s*code|signin\\s*code|sign-in\\s*code|" +
            "m-?pin|t-?pin|2fa|two-factor)\\b"
    )

    private val RELAXED_CONTEXT_REGEX = Regex(
        "(?i)\\b(?:otp|one[- ]?time|verification|verify|passcode|security\\s*code|" +
            "login\\s*code|auth(?:entication)?|confirmation\\s*code|2fa|two-factor|" +
            "do\\s+not\\s+share|don't\\s+share|valid\\s+(?:for\\s+)?\\d+\\s*(?:min|sec))\\b"
    )

    // Tier 1: explicit keyword immediately followed by optional connector and 4-8 digit (or 3-3) code
    private val KEYWORD_BEFORE_CODE_REGEX = Regex(
        "(?i)\\b(?:otp|one[- ]?time\\s*(?:password|passcode|pin|code)|" +
            "verification\\s*code|verify\\s*code|security\\s*code|login\\s*code|" +
            "auth(?:entication)?\\s*code|confirm(?:ation)?\\s*code|passcode|" +
            "secret\\s*code|access\\s*code|code|pin)\\b" +
            "(?:\\s*(?:number|no\\.?)?)?" +
            "(?:\\s*(?:is|[:=\\-#]|is\\s*:))?\\s*" +
            "[\"'(\\[]?(?:G-)?([0-9]{4,8}|[0-9]{3}[- ][0-9]{3})[\"')\\]]?(?![0-9.])"
    )

    // Tier 1b: Google-style "G-123456" prefix
    private val GOOGLE_PREFIX_CODE_REGEX = Regex("(?i)\\bG-([0-9]{6})\\b")

    // Tier 2: 4-8 digit (or 3-3) code followed by "is your ... OTP / verification code"
    private val CODE_BEFORE_KEYWORD_REGEX = Regex(
        "(?i)(?<![0-9+.#/₹$€£])([0-9]{4,8}|[0-9]{3}-[0-9]{3})(?![0-9.])\\s+" +
            "(?:is\\s+)?(?:your\\s+|the\\s+|a\\s+)?(?:[a-zA-Z0-9&._-]+\\s+){0,3}" +
            "(?:otp|one[- ]?time\\s*(?:password|passcode|pin|code)|" +
            "verification\\s*code|security\\s*code|login\\s*code|" +
            "auth(?:entication)?\\s*code|passcode|secret\\s*code|access\\s*code|code)\\b"
    )

    // Tier 3: candidate numeric tokens within a verified OTP sentence
    private val CANDIDATE_CODE_REGEX = Regex(
        "(?<![0-9A-Za-z+])([0-9]{4,8}|[0-9]{3}-[0-9]{3})(?![0-9A-Za-z])"
    )

    // Notification action chip titles such as "Copy 925041", "Copy \"925041\"", "Copy code 925041", "925041"
    private val ACTION_CHIP_REGEX = Regex(
        "(?i)^(?:copy\\s+(?:(?:otp|code|verification\\s*code)\\s+)?)?[\"'“”]?([0-9]{4,8}|[0-9]{3}[- ][0-9]{3})[\"'“”]?$"
    )

    private val NEGATIVE_PREFIX_REGEX = Regex(
        "(?i)(?:" +
            "(?:inr|rs\\.?|usd|eur|gbp|aed|cad|aud|sgd|jpy|₹|\\$|€|£)\\s*|" +
            "(?:ending\\s+(?:with|in)|ending|ends\\s+(?:with|in)|card\\s*(?:no\\.?)?|a/c|acct\\.?|account\\s*(?:no\\.?)?|xx+|\\*{2,}|x{2,})\\s*|" +
            "(?:call|dial|phone|helpline|contact|sms|toll[- ]?free|whatsapp)\\s*(?:us\\s+)?(?:on\\s+|at\\s+)?\\+?|" +
            "(?:ref(?:erence)?|txn|order|invoice|id|ticket|case)\\s*(?:no\\.?|#|id)?\\s*[:=]?\\s*|" +
            "[+/:.-]" +
            ")$"
    )

    private val NEGATIVE_SUFFIX_REGEX = Regex(
        "(?i)^(?:" +
            "\\.[0-9]+|" +
            "[/:][0-9]+|" +
            "\\s*%|" +
            "\\s*(?:mins?|minutes?|secs?|seconds?|hrs?|hours?|days?|months?|years?)\\b" +
            ")"
    )

    private val REDACTED_PLACEHOLDER_REGEX = Regex(
        "(?i)sensitive\\s+notification\\s+content\\s+hidden"
    )

    /**
     * Extracts the best OTP code from a single message or multi-line/stacked notification text.
     * Evaluates individual lines cleanly so stacked notifications (e.g. an OTP line stacked with a
     * non-OTP card-spend alert from the same bank sender) reliably extract the OTP.
     */
    fun extract(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null
        if (REDACTED_PLACEHOLDER_REGEX.containsMatchIn(rawText)) return null

        val lines = rawText.split('\n', '\r')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null

        // When multiple lines exist, evaluate each line independently first so a non-OTP line
        // stacked alongside an OTP line never pollutes keyword/number proximity.
        if (lines.size > 1) {
            var bestMatch: String? = null
            for (line in lines) {
                val found = extractFromSingleBlock(line)
                if (found != null) {
                    // Keep scanning so if two stacked OTP lines exist chronologically,
                    // the later one wins; if only one line is an OTP (e.g. HSBC OTP + spend alert),
                    // that OTP is returned cleanly.
                    bestMatch = found
                }
            }
            if (bestMatch != null) return bestMatch
        }

        return extractFromSingleBlock(lines.joinToString(" "))
    }

    /**
     * Extracts the newest OTP from an ordered list of messages where index 0 is the newest
     * (e.g. reversed `Notification.EXTRA_MESSAGES` or recent inbox query rows).
     */
    fun extractFromMessagesNewestFirst(messages: List<String?>): String? {
        for (msg in messages) {
            val code = extract(msg)
            if (code != null) return code
        }
        return null
    }

    /**
     * Extracts an OTP from notification quick-action button labels such as Google Messages'
     * `"Copy 925041"` or `"925041"` chip.
     */
    fun extractFromActionTitle(actionTitle: String?): String? {
        if (actionTitle.isNullOrBlank()) return null
        val trimmed = actionTitle.trim()
        val match = ACTION_CHIP_REGEX.matchEntire(trimmed) ?: return null
        return normalizeDigits(match.groupValues[1])
    }

    fun extractFromActionTitles(actionTitles: List<String?>): String? {
        for (title in actionTitles) {
            val code = extractFromActionTitle(title)
            if (code != null) return code
        }
        return null
    }

    private fun extractFromSingleBlock(text: String): String? {
        if (text.isBlank() || REDACTED_PLACEHOLDER_REGEX.containsMatchIn(text)) return null

        // Tier 1: explicit keyword immediately before code ("OTP 925041", "code: 482910")
        for (m in KEYWORD_BEFORE_CODE_REGEX.findAll(text)) {
            val group = m.groups[1] ?: continue
            val normalized = normalizeDigits(group.value) ?: continue
            if (!isDisqualified(text, group.range.first, group.range.last + 1, normalized)) {
                return normalized
            }
        }

        // Tier 1b: Google "G-123456" prefix
        for (m in GOOGLE_PREFIX_CODE_REGEX.findAll(text)) {
            val group = m.groups[1] ?: continue
            val normalized = normalizeDigits(group.value) ?: continue
            return normalized
        }

        // Tier 2: code immediately before keyword ("925041 is your HSBC OTP")
        for (m in CODE_BEFORE_KEYWORD_REGEX.findAll(text)) {
            val group = m.groups[1] ?: continue
            val normalized = normalizeDigits(group.value) ?: continue
            if (!isDisqualified(text, group.range.first, group.range.last + 1, normalized)) {
                return normalized
            }
        }

        // Tier 3: sentence-scoped relaxed extraction when an OTP keyword exists in the same sentence
        if (!OTP_KEYWORD_REGEX.containsMatchIn(text) && !RELAXED_CONTEXT_REGEX.containsMatchIn(text)) {
            return null
        }

        val sentences = text.split(Regex("(?<=[.!?])\\s+|;\\s*"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        for (sentence in sentences) {
            val hasStrongKeyword = OTP_KEYWORD_REGEX.containsMatchIn(sentence)
            val hasRelaxedContext = hasStrongKeyword || RELAXED_CONTEXT_REGEX.containsMatchIn(sentence)
            if (!hasRelaxedContext) continue

            val keywordPos = (OTP_KEYWORD_REGEX.find(sentence) ?: RELAXED_CONTEXT_REGEX.find(sentence))
                ?.range?.first ?: 0

            val candidates = ArrayList<Pair<String, Int>>()
            for (m in CANDIDATE_CODE_REGEX.findAll(sentence)) {
                val group = m.groups[1] ?: continue
                val normalized = normalizeDigits(group.value) ?: continue
                if (isDisqualified(sentence, group.range.first, group.range.last + 1, normalized)) {
                    continue
                }
                // Score: prefer 6-digit codes, then proximity to OTP keyword
                val lengthBonus = when (normalized.length) {
                    6 -> 0
                    4, 5 -> 20
                    else -> 40
                }
                val distancePenalty = kotlin.math.abs(group.range.first - keywordPos)
                candidates.add(normalized to (lengthBonus + distancePenalty))
            }
            if (candidates.isNotEmpty()) {
                return candidates.minByOrNull { it.second }?.first
            }
        }

        return null
    }

    private fun normalizeDigits(raw: String): String? {
        val digits = raw.filter { it.isDigit() }
        if (digits.length !in 4..8) return null
        // Reject obvious toll-free prefixes if 7-8 digits or repeated dummy zeros
        if (digits.startsWith("1800") && digits.length >= 7) return null
        return digits
    }

    private fun isDisqualified(text: String, start: Int, end: Int, digits: String): Boolean {
        val prefixStart = (start - 24).coerceAtLeast(0)
        val prefix = text.substring(prefixStart, start)
        if (NEGATIVE_PREFIX_REGEX.containsMatchIn(prefix)) return true

        val suffixEnd = (end + 16).coerceAtMost(text.length)
        val suffix = text.substring(end, suffixEnd)
        if (NEGATIVE_SUFFIX_REGEX.containsMatchIn(suffix)) return true

        // Reject standalone 4-digit calendar years (e.g. 2024..2035) when preceded by month/date words
        if (digits.length == 4) {
            val year = digits.toIntOrNull()
            if (year != null && year in 2020..2035 &&
                Regex("(?i)(?:on|in|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec|dated|exp|valid)\\s*$")
                    .containsMatchIn(prefix)
            ) {
                return true
            }
        }
        return false
    }
}
