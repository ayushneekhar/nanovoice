package com.nanovoice.app.keyboard.snippets

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class SnippetEntry(
    val id: Long = 0L,
    val trigger: String,
    val expansion: String,
    val updatedMs: Long = 0L
)

data class ExpandedSnippet(
    val entry: SnippetEntry,
    val expandedText: String,
    val chipPreview: String,
    val isExactMatch: Boolean
)

data class SnippetMatchResult(
    val matchedToken: String,
    val primary: ExpandedSnippet,
    val alternatives: List<ExpandedSnippet>
)

/**
 * Pure-Kotlin prefix-triggered text snippet matcher & dynamic `{date}` / `{time}` expander.
 *
 * Design guarantees:
 * - Matching a prefix token (e.g. `;em`, `;upi`, `;addr`, `;gh`, `;date`) surfaces the expanded
 *   text as the center prediction chip for explicit 1-tap expansion (NEVER auto-replaces on Space).
 * - Supports dynamic `{date}` (`yyyy-MM-dd`) and `{time}` (`HH:mm`) variables evaluated at tap time.
 * - Zero Android dependencies for deterministic JVM unit testing.
 */
object SnippetEngine {

    const val MAX_TRIGGER_LENGTH = 32
    const val MAX_EXPANSION_LENGTH = 2000

    /** Helpful non-personal starter snippets using live dynamic variables (zero fake PII). */
    val DEFAULT_SNIPPETS: List<SnippetEntry> = listOf(
        SnippetEntry(trigger = ";date", expansion = "{date}"),
        SnippetEntry(trigger = ";time", expansion = "{time}"),
        SnippetEntry(trigger = ";now", expansion = "{date} {time}")
    )

    private val DATE_VAR_REGEX = Regex("\\{date\\}", RegexOption.IGNORE_CASE)
    private val TIME_VAR_REGEX = Regex("\\{time\\}", RegexOption.IGNORE_CASE)

    fun normalizeTrigger(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_TRIGGER_LENGTH) return ""
        if (trimmed.any { it.isWhitespace() }) return ""
        return trimmed.lowercase(Locale.ROOT)
    }

    fun isValidTrigger(raw: String): Boolean = normalizeTrigger(raw).isNotEmpty()

    /**
     * Returns the set of leading non-alphanumeric prefix characters used by configured snippets
     * (e.g. `;`, `/`, `:`) so the keyboard knows not to auto-insert a trailing space right after
     * typing that prefix character at the start of a token.
     */
    fun leadingPrefixChars(snippets: List<SnippetEntry>): Set<Char> {
        val out = HashSet<Char>()
        for (entry in snippets) {
            val trig = normalizeTrigger(entry.trigger)
            if (trig.isNotEmpty() && !trig[0].isLetterOrDigit()) {
                out.add(trig[0])
            }
        }
        return out
    }

    /**
     * Expands dynamic `{date}` and `{time}` template variables (case-insensitive).
     */
    fun expandTemplate(
        template: String,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.US
    ): String {
        if (!template.contains('{')) return template
        val now = Date(nowMs)
        var result = template
        if (DATE_VAR_REGEX.containsMatchIn(result)) {
            val fmt = SimpleDateFormat("yyyy-MM-dd", locale).apply { this.timeZone = timeZone }
            val dateStr = fmt.format(now)
            result = DATE_VAR_REGEX.replace(result) { dateStr }
        }
        if (TIME_VAR_REGEX.containsMatchIn(result)) {
            val fmt = SimpleDateFormat("HH:mm", locale).apply { this.timeZone = timeZone }
            val timeStr = fmt.format(now)
            result = TIME_VAR_REGEX.replace(result) { timeStr }
        }
        return result
    }

    /**
     * Extracts the contiguous non-whitespace token immediately preceding the cursor,
     * or `null` if the cursor sits at start/whitespace or the token exceeds [MAX_TRIGGER_LENGTH].
     */
    fun extractTrailingToken(textBeforeCursor: CharSequence?): String? {
        if (textBeforeCursor.isNullOrEmpty()) return null
        var start = textBeforeCursor.length
        while (start > 0 && !textBeforeCursor[start - 1].isWhitespace()) {
            start--
        }
        if (start == textBeforeCursor.length) return null
        val len = textBeforeCursor.length - start
        if (len > MAX_TRIGGER_LENGTH) return null
        return textBeforeCursor.subSequence(start, textBeforeCursor.length).toString()
    }

    /**
     * Finds snippet matches for the trailing token before the cursor.
     *
     * Matching rules:
     * - Exact match against any trigger ALWAYS surfaces in the center chip.
     * - Prefix matches surface for tokens of length >= 2 starting with a non-letter prefix char
     *   (e.g. typing `;ad` surfaces `;addr`), avoiding false popups during normal English prose.
     */
    fun findMatches(
        textBeforeCursor: CharSequence?,
        snippets: List<SnippetEntry>,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.US
    ): SnippetMatchResult? {
        if (snippets.isEmpty()) return null
        val rawToken = extractTrailingToken(textBeforeCursor) ?: return null
        val tokenLower = rawToken.lowercase(Locale.ROOT)
        val allowPrefix = tokenLower.length >= 2 && !tokenLower[0].isLetterOrDigit()

        val exactMatches = ArrayList<SnippetEntry>(1)
        val prefixMatches = ArrayList<SnippetEntry>(4)

        for (entry in snippets) {
            val trig = normalizeTrigger(entry.trigger)
            if (trig.isEmpty() || entry.expansion.isEmpty()) continue
            if (trig == tokenLower) {
                exactMatches.add(entry)
            } else if (allowPrefix && trig.startsWith(tokenLower)) {
                prefixMatches.add(entry)
            }
        }

        if (exactMatches.isEmpty() && prefixMatches.isEmpty()) return null

        prefixMatches.sortWith(compareBy<SnippetEntry> { it.trigger.length }.thenBy { it.trigger.lowercase(Locale.ROOT) })

        val ordered = ArrayList<ExpandedSnippet>(3)
        for (e in exactMatches) {
            val expanded = expandTemplate(e.expansion, nowMs, timeZone, locale)
            ordered.add(
                ExpandedSnippet(
                    entry = e,
                    expandedText = expanded,
                    chipPreview = formatChipPreview(expanded),
                    isExactMatch = true
                )
            )
        }
        for (e in prefixMatches) {
            if (ordered.size >= 3) break
            val expanded = expandTemplate(e.expansion, nowMs, timeZone, locale)
            ordered.add(
                ExpandedSnippet(
                    entry = e,
                    expandedText = expanded,
                    chipPreview = formatChipPreview(expanded),
                    isExactMatch = false
                )
            )
        }

        val primary = ordered.firstOrNull() ?: return null
        return SnippetMatchResult(
            matchedToken = rawToken,
            primary = primary,
            alternatives = ordered.drop(1)
        )
    }

    /**
     * Condenses multi-line or long snippet expansions into a crisp single-line toolbar chip label.
     */
    fun formatChipPreview(expandedText: String, maxChars: Int = 26): String {
        val singleLine = expandedText
            .replace("\r\n", " ")
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('\t', ' ')
            .replace(Regex(" {2,}"), " ")
            .trim()
        if (singleLine.length <= maxChars) return singleLine
        return singleLine.substring(0, (maxChars - 1).coerceAtLeast(1)).trimEnd() + "\u2026"
    }
}
