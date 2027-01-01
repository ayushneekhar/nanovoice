package com.nanovoice.app.asr

import com.nanovoice.app.keyboard.dict.PersonalWordStat
import kotlin.math.abs
import kotlin.math.min

data class VocabReplacementEntry(
    val id: Long = 0L,
    val spoken: String,
    val replacement: String,
    val isDefault: Boolean = false,
    val updatedMs: Long = 0L
)

/**
 * Pure-Kotlin, word-boundary-safe ASR pronunciation & vocabulary replacer.
 *
 * Combines:
 * 1. Built-in + user-editable pronunciation/correction entries (e.g. `"tail scale" -> "Tailscale"`,
 *    `"jelly fin" -> "Jellyfin"`, `"amreeta" -> "Amrita"`), longest-phrase-first in a single pass.
 * 2. Automatic boosting of strongly learned words from `PersonalLanguageModelDb`:
 *    - Joins split compound personal words (e.g. `"home lab"` -> `"homelab"` if learned)
 *    - Corrects phonetically similar ASR misspellings of unknown tokens to learned personal words
 *      without ever touching known base English words.
 *
 * Guarantees strict word-boundary safety (e.g. `"upi"` never alters `"stupid"`, `"amrita"` never
 * alters `"amritanand"`) and intelligent casing preservation.
 */
object VocabularyReplacer {

    private data class ScanToken(
        val raw: String,
        val lower: String,
        val start: Int,
        val end: Int,
        val hasLeftBoundary: Boolean,
        val hasRightBoundary: Boolean
    )

    private data class CompiledRule(
        val key: String,
        val wordCount: Int,
        val replacement: String,
        val isDefault: Boolean
    )

    private val SPLIT_JOIN_STOPWORDS = setOf(
        "the", "and", "for", "are", "but", "not", "you", "all", "can", "had",
        "her", "was", "one", "our", "out", "day", "get", "has", "him", "his",
        "how", "man", "new", "now", "old", "see", "two", "way", "who", "did",
        "its", "let", "put", "say", "she", "too", "use", "with", "that", "this",
        "from", "have", "they", "will", "what", "when", "make", "like", "just",
        "into", "over", "such", "some", "them", "then", "than", "very", "well"
    )

    /**
     * Curated sensible defaults for common tech, self-hosted, & personal/Hinglish ASR mishearings.
     * Deliberately excludes ambiguous everyday English words so defaults never cause false positives.
     */
    val DEFAULT_ENTRIES: List<VocabReplacementEntry> = listOf(
        VocabReplacementEntry(spoken = "tail scale", replacement = "Tailscale", isDefault = true),
        VocabReplacementEntry(spoken = "tailscale", replacement = "Tailscale", isDefault = true),
        VocabReplacementEntry(spoken = "tail net", replacement = "Tailnet", isDefault = true),
        VocabReplacementEntry(spoken = "jelly fin", replacement = "Jellyfin", isDefault = true),
        VocabReplacementEntry(spoken = "jellyfin", replacement = "Jellyfin", isDefault = true),
        VocabReplacementEntry(spoken = "jelly seerr", replacement = "Jellyseerr", isDefault = true),
        VocabReplacementEntry(spoken = "sync play", replacement = "SyncPlay", isDefault = true),
        VocabReplacementEntry(spoken = "syncplay", replacement = "SyncPlay", isDefault = true),
        VocabReplacementEntry(spoken = "anti gravity", replacement = "Antigravity", isDefault = true),
        VocabReplacementEntry(spoken = "antigravity", replacement = "Antigravity", isDefault = true),
        VocabReplacementEntry(spoken = "rippling", replacement = "Rippling", isDefault = true),
        VocabReplacementEntry(spoken = "amreeta", replacement = "Amrita", isDefault = true),
        VocabReplacementEntry(spoken = "amrita", replacement = "Amrita", isDefault = true),
        VocabReplacementEntry(spoken = "amrutha", replacement = "Amrita", isDefault = true),
        VocabReplacementEntry(spoken = "nano voice", replacement = "NanoVoice", isDefault = true),
        VocabReplacementEntry(spoken = "nanovoice", replacement = "NanoVoice", isDefault = true),
        VocabReplacementEntry(spoken = "radarr", replacement = "Radarr", isDefault = true),
        VocabReplacementEntry(spoken = "sonarr", replacement = "Sonarr", isDefault = true),
        VocabReplacementEntry(spoken = "prowlarr", replacement = "Prowlarr", isDefault = true),
        VocabReplacementEntry(spoken = "bit warden", replacement = "Bitwarden", isDefault = true),
        VocabReplacementEntry(spoken = "bitwarden", replacement = "Bitwarden", isDefault = true),
        VocabReplacementEntry(spoken = "git hub", replacement = "GitHub", isDefault = true),
        VocabReplacementEntry(spoken = "github", replacement = "GitHub", isDefault = true),
        VocabReplacementEntry(spoken = "chat gpt", replacement = "ChatGPT", isDefault = true),
        VocabReplacementEntry(spoken = "open ai", replacement = "OpenAI", isDefault = true),
        VocabReplacementEntry(spoken = "swift key", replacement = "SwiftKey", isDefault = true),
        VocabReplacementEntry(spoken = "whats app", replacement = "WhatsApp", isDefault = true),
        VocabReplacementEntry(spoken = "you tube", replacement = "YouTube", isDefault = true),
        VocabReplacementEntry(spoken = "wire guard", replacement = "WireGuard", isDefault = true),
        VocabReplacementEntry(spoken = "cloud flare", replacement = "Cloudflare", isDefault = true),
        VocabReplacementEntry(spoken = "r clone", replacement = "rclone", isDefault = true),
        VocabReplacementEntry(spoken = "mac mini", replacement = "Mac mini", isDefault = true),
        VocabReplacementEntry(spoken = "hinglish", replacement = "Hinglish", isDefault = true),
        VocabReplacementEntry(spoken = "bengaluru", replacement = "Bengaluru", isDefault = true),
        VocabReplacementEntry(spoken = "upi", replacement = "UPI", isDefault = true),
        VocabReplacementEntry(spoken = "otp", replacement = "OTP", isDefault = true),
        VocabReplacementEntry(spoken = "ayush", replacement = "Ayush", isDefault = true),
        VocabReplacementEntry(spoken = "aayush", replacement = "Ayush", isDefault = true),
        VocabReplacementEntry(spoken = "neekhar", replacement = "Neekhar", isDefault = true)
    )

    fun normalizeSpokenKey(raw: String): String =
        raw.trim()
            .replace('-', ' ')
            .replace(Regex("\\s+"), " ")
            .lowercase()

    /**
     * Applies explicit pronunciation rules + personal-LM vocabulary boosting to [text] in a single
     * word-boundary-safe pass.
     */
    fun apply(
        text: String,
        rules: List<VocabReplacementEntry>,
        personalWords: Map<String, PersonalWordStat> = emptyMap(),
        isKnownBaseWord: (String) -> Boolean = { false }
    ): String {
        if (text.isEmpty()) return text
        if (rules.isEmpty() && personalWords.isEmpty()) return text

        val tokens = scanTokens(text)
        if (tokens.isEmpty()) return text

        // Build rule lookup indexed by normalized spoken phrase; user rules override defaults
        val ruleMap = HashMap<String, CompiledRule>(rules.size * 2 + 8)
        var maxRuleWords = 0
        for (entry in rules) {
            val key = normalizeSpokenKey(entry.spoken)
            val rep = entry.replacement.trim()
            if (key.isEmpty() || rep.isEmpty()) continue
            val wordCount = key.count { it == ' ' } + 1
            val existing = ruleMap[key]
            if (existing == null || (existing.isDefault && !entry.isDefault)) {
                ruleMap[key] = CompiledRule(key, wordCount, rep, entry.isDefault)
                if (wordCount > maxRuleWords) maxRuleWords = wordCount
            }
        }

        // Index eligible personal words (alphabetic, count >= 2 or explicitly protected)
        val eligiblePersonal = if (personalWords.isNotEmpty()) {
            personalWords.entries
                .filter { (w, stat) ->
                    w.length >= 4 &&
                        w.all { it.isLetter() } &&
                        (stat.explicitlyProtected || stat.count >= 2)
                }
                .associate { it.key.lowercase() to it.value }
        } else {
            emptyMap()
        }

        val personalByFirstChar = if (eligiblePersonal.isNotEmpty()) {
            eligiblePersonal.keys.groupBy { it[0] }
        } else {
            emptyMap()
        }

        val out = StringBuilder(text.length + 16)
        var lastCopied = 0
        var i = 0

        while (i < tokens.size) {
            val startTok = tokens[i]

            // 1. Try explicit pronunciation rules (longest phrase first)
            var matchedLen = 0
            var matchedRule: CompiledRule? = null
            if (startTok.hasLeftBoundary && maxRuleWords > 0) {
                val maxTry = min(maxRuleWords, tokens.size - i)
                for (len in maxTry downTo 1) {
                    val endTok = tokens[i + len - 1]
                    if (!endTok.hasRightBoundary) continue
                    if (!hasPurePhraseSeparators(text, tokens, i, i + len - 1)) continue
                    val phraseKey = buildPhraseKey(tokens, i, len)
                    val rule = ruleMap[phraseKey]
                    if (rule != null) {
                        matchedLen = len
                        matchedRule = rule
                        break
                    }
                }
            }

            if (matchedRule != null && matchedLen > 0) {
                val endTok = tokens[i + matchedLen - 1]
                out.append(text, lastCopied, startTok.start)
                val matchedRaw = text.substring(startTok.start, endTok.end)
                out.append(applyRuleCasing(matchedRaw, matchedRule.replacement))
                lastCopied = endTok.end
                i += matchedLen
                continue
            }

            // 2. Try personal-LM compound split-word join (e.g. "home lab" -> "homelab")
            if (eligiblePersonal.isNotEmpty() &&
                i + 1 < tokens.size &&
                startTok.hasLeftBoundary &&
                tokens[i + 1].hasRightBoundary &&
                startTok.lower.length >= 3 &&
                tokens[i + 1].lower.length >= 3 &&
                startTok.lower !in SPLIT_JOIN_STOPWORDS &&
                tokens[i + 1].lower !in SPLIT_JOIN_STOPWORDS &&
                hasPurePhraseSeparators(text, tokens, i, i + 1)
            ) {
                val joined = startTok.lower + tokens[i + 1].lower
                val stat = eligiblePersonal[joined]
                if (stat != null && (!isKnownBaseWord(joined) || stat.explicitlyProtected)) {
                    val endTok = tokens[i + 1]
                    out.append(text, lastCopied, startTok.start)
                    val matchedRaw = text.substring(startTok.start, endTok.end)
                    out.append(applyPersonalWordCasing(matchedRaw, joined))
                    lastCopied = endTok.end
                    i += 2
                    continue
                }
            }

            // 3. Try personal-LM single-word phonetic boost for unknown ASR tokens
            if (eligiblePersonal.isNotEmpty() &&
                startTok.hasLeftBoundary &&
                startTok.hasRightBoundary &&
                startTok.lower.length >= 5 &&
                startTok.lower.all { it.isLetter() } &&
                !isKnownBaseWord(startTok.lower) &&
                startTok.lower !in eligiblePersonal
            ) {
                val boosted = findBestPersonalBoost(
                    tokenLower = startTok.lower,
                    candidates = personalByFirstChar[startTok.lower[0]].orEmpty(),
                    stats = eligiblePersonal,
                    isKnownBaseWord = isKnownBaseWord
                )
                if (boosted != null) {
                    out.append(text, lastCopied, startTok.start)
                    out.append(applyPersonalWordCasing(startTok.raw, boosted))
                    lastCopied = startTok.end
                    i++
                    continue
                }
            }

            i++
        }

        if (lastCopied < text.length) {
            out.append(text, lastCopied, text.length)
        }
        return out.toString()
    }

    private fun findBestPersonalBoost(
        tokenLower: String,
        candidates: List<String>,
        stats: Map<String, PersonalWordStat>,
        isKnownBaseWord: (String) -> Boolean
    ): String? {
        if (candidates.isEmpty()) return null
        val tokenPhonetic = phoneticKey(tokenLower)
        var bestWord: String? = null
        var bestDist = Int.MAX_VALUE
        var bestScore = Int.MIN_VALUE

        for (cand in candidates) {
            if (cand == tokenLower) continue
            val lenDiff = abs(cand.length - tokenLower.length)
            if (lenDiff > 2) continue
            val stat = stats[cand] ?: continue
            // Don't coerce an unknown token into a generic base English word unless explicitly protected
            if (isKnownBaseWord(cand) && !stat.explicitlyProtected) continue

            val dist = damerauLevenshtein(tokenLower, cand)
            val phoneticMatch = tokenPhonetic.length >= 3 && tokenPhonetic == phoneticKey(cand)
            // Keyboard protection expresses spelling preference, not pronunciation.
            // Never import a nearby mistap or a swapped pair of letters into dictation.
            if (!phoneticMatch || dist > 2 || isAdjacentSwap(tokenLower, cand)) continue

            val score = (if (stat.explicitlyProtected) 100 else 0) +
                stat.count * 5 -
                dist * 30

            if (dist < bestDist || (dist == bestDist && score > bestScore)) {
                bestDist = dist
                bestScore = score
                bestWord = cand
            }
        }
        return bestWord
    }

    private fun isAdjacentSwap(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        val i = a.indices.firstOrNull { a[it] != b[it] } ?: return false
        return i + 1 < a.length && a[i] == b[i + 1] && a[i + 1] == b[i] &&
            a.regionMatches(i + 2, b, i + 2, a.length - i - 2)
    }

    /**
     * Lightweight Indic/English phonetic skeleton collapsing common ASR vowel/digraph confusions:
     * `ee`/`i`, `oo`/`u`, `aa`/`a`, `ph`/`f`, `c`/`k`, `th`/`t`, `dh`/`d`, `bh`/`b`, `sh`/`s`,
     * and consecutive duplicate letters (e.g. `"amreeta"` and `"amrita"` both -> `"amrt"`).
     */
    internal fun phoneticKey(word: String): String {
        if (word.isEmpty()) return ""
        val normalized = word.lowercase()
            .replace("ph", "f")
            .replace("ck", "k")
            .replace("th", "t")
            .replace("dh", "d")
            .replace("bh", "b")
            .replace("kh", "k")
            .replace("gh", "g")
            .replace("sh", "s")
            .replace("ch", "c")
            .replace("ee", "i")
            .replace("oo", "u")
            .replace("aa", "a")
            .replace('c', 'k')
            .replace('q', 'k')
            .replace('w', 'v')
            .replace('z', 's')

        val sb = StringBuilder(normalized.length)
        var prev = '\u0000'
        for ((idx, ch) in normalized.withIndex()) {
            if (ch == prev) continue
            prev = ch
            // Keep leading vowel, drop interior vowels to match phonetic consonant skeleton
            if (idx == 0 || ch !in VOWELS) {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    internal fun damerauLevenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (m == 0) return n
        if (n == 0) return m
        val d = Array(m + 1) { IntArray(n + 1) }
        for (i in 0..m) d[i][0] = i
        for (j in 0..n) d[0][j] = j

        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = min(
                    min(d[i - 1][j] + 1, d[i][j - 1] + 1),
                    d[i - 1][j - 1] + cost
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = min(best, d[i - 2][j - 2] + 1)
                }
                d[i][j] = best
            }
        }
        return d[m][n]
    }

    private fun applyRuleCasing(matchedRaw: String, replacement: String): String {
        val letters = matchedRaw.filter { it.isLetter() }
        val isAllCapsSource = letters.length >= 2 && letters.all { it.isUpperCase() }
        if (isAllCapsSource) {
            return replacement.uppercase()
        }

        val replacementHasUpper = replacement.any { it.isUpperCase() }
        if (replacementHasUpper) {
            // Canonical branded casing like "Tailscale", "SyncPlay", "GitHub", "Mac mini", "UPI"
            return replacement
        }

        // All-lowercase replacement: preserve Title Case / sentence-start capitalization from source
        val isTitleSource = matchedRaw.firstOrNull { it.isLetter() }?.isUpperCase() == true
        return if (isTitleSource) {
            replacement.replaceFirstChar { it.uppercaseChar() }
        } else {
            replacement
        }
    }

    private fun applyPersonalWordCasing(matchedRaw: String, personalLower: String): String {
        val letters = matchedRaw.filter { it.isLetter() }
        if (letters.length >= 2 && letters.all { it.isUpperCase() }) {
            return personalLower.uppercase()
        }
        val firstLetterUpper = matchedRaw.firstOrNull { it.isLetter() }?.isUpperCase() == true
        return if (firstLetterUpper) {
            personalLower.replaceFirstChar { it.uppercaseChar() }
        } else {
            personalLower
        }
    }

    private fun hasPurePhraseSeparators(
        text: String,
        tokens: List<ScanToken>,
        startIdx: Int,
        endIdx: Int
    ): Boolean {
        for (k in startIdx until endIdx) {
            val sep = text.substring(tokens[k].end, tokens[k + 1].start)
            if (sep.isEmpty()) return false
            val validSep = sep.all { it == ' ' || it == '\t' || it == '\u00A0' } || sep == "-"
            if (!validSep) return false
        }
        return true
    }

    private fun buildPhraseKey(tokens: List<ScanToken>, startIdx: Int, len: Int): String {
        if (len == 1) return tokens[startIdx].lower
        val sb = StringBuilder()
        for (k in 0 until len) {
            if (k > 0) sb.append(' ')
            sb.append(tokens[startIdx + k].lower)
        }
        return sb.toString()
    }

    /**
     * Scans word tokens while marking strict word boundaries:
     * - Possessive `'s` / `’s` right after a word keeps the word's right boundary intact
     *   (e.g. `"amreeta's laptop"` -> `"Amrita's laptop"`).
     * - Non-possessive contractions (e.g. `"don't"`, `"o'clock"`) keep internal boundaries false
     *   so single-word rules never alter half of a contraction.
     */
    private fun scanTokens(text: String): List<ScanToken> {
        val out = ArrayList<ScanToken>()
        val n = text.length
        var i = 0
        while (i < n) {
            if (text[i].isLetterOrDigit()) {
                val start = i
                i++
                while (i < n && text[i].isLetterOrDigit()) {
                    i++
                }
                val end = i
                val leftOk = isCleanLeftBoundary(text, start)
                val rightOk = isCleanRightBoundary(text, end)
                val raw = text.substring(start, end)
                out.add(
                    ScanToken(
                        raw = raw,
                        lower = raw.lowercase(),
                        start = start,
                        end = end,
                        hasLeftBoundary = leftOk,
                        hasRightBoundary = rightOk
                    )
                )
            } else {
                i++
            }
        }
        return out
    }

    private fun isCleanLeftBoundary(text: String, start: Int): Boolean {
        if (start == 0) return true
        val prev = text[start - 1]
        if (prev.isLetterOrDigit() || prev == '_') return false
        // Reject second half of a contraction (e.g. "t" in "don't", "s" in "amreeta's")
        if ((prev == '\'' || prev == '\u2019') && start >= 2 && text[start - 2].isLetter()) {
            return false
        }
        return true
    }

    private fun isCleanRightBoundary(text: String, end: Int): Boolean {
        if (end >= text.length) return true
        val next = text[end]
        if (next.isLetterOrDigit() || next == '_') return false
        if (next == '\'' || next == '\u2019') {
            // Allow possessive "'s" followed by a word boundary, reject other contractions like "don't"
            if (end + 1 < text.length && text[end + 1].isLetter()) {
                val isPossessiveS = (text[end + 1] == 's' || text[end + 1] == 'S') &&
                    (end + 2 >= text.length || !text[end + 2].isLetterOrDigit())
                return isPossessiveS
            }
        }
        return true
    }

    private val VOWELS = setOf('a', 'e', 'i', 'o', 'u', 'y')
}
