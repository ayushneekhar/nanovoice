package com.nanovoice.app.keyboard.dict

import com.nanovoice.app.ime.panels.EmojiCatalog
import com.nanovoice.app.keyboard.swipe.QwertyGeometry
import com.nanovoice.app.keyboard.touch.SpatialCostProvider
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Result rendered in the 3-slot SwiftKey prediction bar (+ optional contextual emoji pill):
 * - [left]: verbatim typed text when misspelled, or 2nd suggestion
 * - [center]: bold/default candidate (auto-applied on Space/punctuation when [autoApplyCenter] is true)
 * - [right]: 3rd suggestion / completion
 * - [emojiSuggestion]: optional high-confidence contextual emoji pill shown alongside text slots
 */
data class PredictionBarSuggestions(
    val left: String = "",
    val center: String = "",
    val right: String = "",
    val autoApplyCenter: Boolean = false,
    val emojiSuggestion: String = "",
    val isLeftRevertChip: Boolean = false,
    val revertOriginalWord: String = "",
    val isCenterSpecialChip: Boolean = false
) {
    fun isEmpty(): Boolean =
        left.isEmpty() && center.isEmpty() && right.isEmpty() && emojiSuggestion.isEmpty()
}

data class DictionaryEntry(
    val word: String,
    val frequency: Int
)

data class ScoredDictCandidate(
    val word: String,
    val score: Float
)

data class PersonalWordStat(
    val count: Int,
    val lastUsedMs: Long,
    val explicitlyProtected: Boolean = false
)

data class PersonalBigramStat(
    val count: Int,
    val lastUsedMs: Long
)

/**
 * Self-improving on-device English + Hinglish dictionary, keyboard-aware autocorrect,
 * prefix autocomplete, and frequency+recency bigram next-word predictor.
 *
 * Key guarantees:
 * 1. Any word already typed & learned by the user (or restored via backspace-undo / left-slot tap)
 *    is STRICTLY protected and NEVER overwritten by autocorrect.
 * 2. Optional built-in Hinglish / Romanized Hindi vocabulary (~4,000+ everyday words + bigrams)
 *    is toggleable at runtime and included in tap typing, predictions, and swipe-to-type.
 * 3. Long-press forgetting removes learned words and suppresses unwanted suggestions.
 *
 * Pure Kotlin (zero Android framework dependencies) for deterministic JVM unit testing.
 */
class DictionaryEngine {

    private class TrieNode {
        var children: Array<TrieNode?>? = null
        var topWordIds: IntArray = IntArray(0)
        var topCount: Int = 0

        fun addTopWord(wordId: Int, freq: Int, freqs: IntArray) {
            if (topCount < TRIE_TOP_K) {
                if (topWordIds.isEmpty()) topWordIds = IntArray(TRIE_TOP_K)
                topWordIds[topCount++] = wordId
                sortTop(freqs)
                return
            }
            val lastFreq = freqs[topWordIds[TRIE_TOP_K - 1]]
            if (freq > lastFreq) {
                topWordIds[TRIE_TOP_K - 1] = wordId
                sortTop(freqs)
            }
        }

        private fun sortTop(freqs: IntArray) {
            for (i in 1 until topCount) {
                val id = topWordIds[i]
                val f = freqs[id]
                var j = i - 1
                while (j >= 0 && freqs[topWordIds[j]] < f) {
                    topWordIds[j + 1] = topWordIds[j]
                    j--
                }
                topWordIds[j + 1] = id
            }
        }
    }

    @Volatile
    var isLoaded: Boolean = false
        private set

    @Volatile
    var hinglishEnabled: Boolean = true
        private set

    /**
     * Optional personal key-confusion costs (adaptive touch calibration). When set, typed->intended
     * pairs the user often mistaps (e.g. `i`->`o`) cost less in the spatial edit distance.
     */
    @Volatile
    var spatialCostProvider: SpatialCostProvider? = null

    // Immutable raw loaded layers so toggling Hinglish rebuilds cleanly
    private var englishEntries: List<DictionaryEntry> = emptyList()
    private var hinglishEntries: List<DictionaryEntry> = emptyList()

    // Active compiled lookup structures
    private var words: Array<String> = emptyArray()
    private var frequencies: IntArray = IntArray(0)
    private var englishFrequencies: IntArray = IntArray(0)
    private var isHinglishWordFlags: BooleanArray = BooleanArray(0)
    private var wordToId: HashMap<String, Int> = HashMap()
    private var trieRoot: TrieNode = TrieNode()
    private var delete1Index: HashMap<String, IntArray> = HashMap()
    // Length-bucketed top common word IDs for <0.5ms QWERTY-proximity multi-typo search (e.g. ibyl -> only, lartyl -> partly)
    private var wordsByLength: Array<IntArray> = Array(MAX_SPATIAL_LEN + 1) { IntArray(0) }

    // Self-improving personal language model
    private val personalLock = Any()
    private val personalWords = HashMap<String, PersonalWordStat>()
    private val personalBigrams = HashMap<String, HashMap<String, PersonalBigramStat>>()
    private val blockedWords = HashSet<String>()

    /**
     * Transparently loads English + optional Hinglish dictionary streams whether plain UTF-8 text
     * or GZIP-compressed (auto-detects GZIP magic header `0x1F 0x8B`).
     */
    fun loadFromAutoStreams(
        englishStream: InputStream,
        hinglishStream: InputStream? = null,
        enableHinglish: Boolean = true
    ) {
        val en = readAutoEntries(englishStream)
        val hi = if (hinglishStream != null) readAutoEntries(hinglishStream) else emptyList()
        englishEntries = en
        hinglishEntries = hi
        hinglishEnabled = enableHinglish
        rebuildActiveIndices()
    }

    fun loadFromGzipStreams(
        englishStream: InputStream,
        hinglishStream: InputStream? = null,
        enableHinglish: Boolean = true
    ) {
        loadFromAutoStreams(englishStream, hinglishStream, enableHinglish)
    }

    fun loadFromGzipStream(stream: InputStream) {
        loadFromAutoStreams(stream, null, enableHinglish = hinglishEnabled)
    }

    fun loadFromPlainStream(stream: InputStream) {
        loadFromAutoStreams(stream, null, enableHinglish = hinglishEnabled)
    }

    fun loadFromEntries(
        english: List<DictionaryEntry>,
        hinglish: List<DictionaryEntry> = emptyList(),
        enableHinglish: Boolean = true
    ) {
        englishEntries = english
        hinglishEntries = hinglish
        hinglishEnabled = enableHinglish
        rebuildActiveIndices()
    }

    fun setHinglishEnabled(enabled: Boolean): Boolean {
        if (hinglishEnabled == enabled) return false
        hinglishEnabled = enabled
        if (englishEntries.isNotEmpty() || hinglishEntries.isNotEmpty()) {
            rebuildActiveIndices()
        }
        return true
    }

    private fun readAutoEntries(stream: InputStream): List<DictionaryEntry> {
        val buffered = if (stream.markSupported()) stream else BufferedInputStream(stream, 8192)
        buffered.mark(4)
        val b0 = buffered.read()
        val b1 = buffered.read()
        buffered.reset()
        val isGzip = (b0 == 0x1F && b1 == 0x8B)
        val effective: InputStream = if (isGzip) GZIPInputStream(buffered) else buffered
        return BufferedReader(InputStreamReader(effective, Charsets.UTF_8)).use { reader ->
            parseEntries(reader)
        }
    }

    private fun parseEntries(reader: BufferedReader): List<DictionaryEntry> {
        val list = ArrayList<DictionaryEntry>(4096)
        var line = reader.readLine()
        while (line != null) {
            val tab = line.indexOf('\t')
            if (tab > 0) {
                val w = line.substring(0, tab).trim().lowercase()
                val f = line.substring(tab + 1).trim().toIntOrNull() ?: 1
                if (w.isNotEmpty()) {
                    list.add(DictionaryEntry(w, f))
                }
            }
            line = reader.readLine()
        }
        return list
    }

    private fun rebuildActiveIndices() {
        val enMap = HashMap<String, Int>(englishEntries.size * 4 / 3 + 16)
        for (e in englishEntries) {
            enMap[e.word] = max(enMap[e.word] ?: 0, e.frequency)
        }

        val hiSet = HashSet<String>(if (hinglishEnabled) hinglishEntries.size * 4 / 3 + 16 else 16)
        val merged = HashMap<String, Int>(englishEntries.size + hinglishEntries.size + 64)
        for ((w, f) in enMap) {
            merged[w] = f
        }
        if (hinglishEnabled) {
            for (h in hinglishEntries) {
                hiSet.add(h.word)
                // Normalize Hinglish dictionary synthetic frequencies so core Hinglish words stay
                // high-priority while never artificially outranking everyday English words (e.g. couple vs chhupe).
                val normalizedHiFreq = when {
                    h.frequency >= 700_000 -> HINGLISH_TIER1_FREQ
                    h.frequency >= 200_000 -> HINGLISH_TIER2_FREQ
                    else -> h.frequency
                }
                merged[h.word] = max(merged[h.word] ?: 0, normalizedHiFreq)
            }
        }
        val sorted = merged.entries
            .map { DictionaryEntry(it.key, it.value) }
            .sortedByDescending { it.frequency }
        buildIndices(sorted, enMap, hiSet)
    }

    private fun buildIndices(
        entries: List<DictionaryEntry>,
        enMap: Map<String, Int>,
        hiSet: Set<String>
    ) {
        val n = entries.size
        val wArr = Array(n) { entries[it].word }
        val fArr = IntArray(n) { entries[it].frequency }
        val enArr = IntArray(n) { enMap[entries[it].word] ?: 0 }
        val hiArr = BooleanArray(n) { entries[it].word in hiSet }
        val map = HashMap<String, Int>(n * 4 / 3 + 16)
        val root = TrieNode()
        val del1 = HashMap<String, MutableList<Int>>(96_000)

        for (i in 0 until n) {
            val w = wArr[i]
            val f = fArr[i]
            map[w] = i

            var node = root
            val maxDepth = min(w.length, MAX_TRIE_DEPTH)
            for (d in 0 until maxDepth) {
                val idx = charToTrieIndex(w[d])
                if (idx < 0) break
                var children = node.children
                if (children == null) {
                    children = arrayOfNulls(TRIE_ALPHABET_SIZE)
                    node.children = children
                }
                var next = children[idx]
                if (next == null) {
                    next = TrieNode()
                    children[idx] = next
                }
                node = next
                node.addTopWord(i, f, fArr)
            }

            if (i < DELETE_INDEX_WORD_LIMIT && w.length in 3..16) {
                val sb = StringBuilder(w.length - 1)
                for (pos in w.indices) {
                    sb.setLength(0)
                    sb.append(w, 0, pos)
                    sb.append(w, pos + 1, w.length)
                    val key = sb.toString()
                    val bucket = del1.getOrPut(key) { ArrayList(3) }
                    if (bucket.size < DELETE_BUCKET_MAX) {
                        bucket.add(i)
                    }
                }
            }
        }

        val compactDel1 = HashMap<String, IntArray>(del1.size * 4 / 3 + 16)
        for ((k, v) in del1) {
            compactDel1[k] = v.toIntArray()
        }

        // Build length-bucketed index for top SPATIAL_SCAN_WORD_LIMIT words (O(L) QWERTY fat-finger search)
        val lenBuckets = Array(MAX_SPATIAL_LEN + 1) { ArrayList<Int>(256) }
        val spatialLimit = min(n, SPATIAL_SCAN_WORD_LIMIT)
        for (i in 0 until spatialLimit) {
            val len = wArr[i].length
            if (len in 2..MAX_SPATIAL_LEN) {
                lenBuckets[len].add(i)
            }
        }
        val compactByLen = Array(MAX_SPATIAL_LEN + 1) { lenBuckets[it].toIntArray() }

        words = wArr
        frequencies = fArr
        englishFrequencies = enArr
        isHinglishWordFlags = hiArr
        wordToId = map
        trieRoot = root
        delete1Index = compactDel1
        wordsByLength = compactByLen
        isLoaded = true
    }

    /**
     * Returns top dictionary + Hinglish + personal words for building SwipeDecoder templates.
     */
    fun topWordsForSwipe(limit: Int = 24_000): List<DictionaryEntry> {
        val wArr = words
        val fArr = frequencies
        val combined = LinkedHashMap<String, Int>(min(limit, wArr.size) + 256)

        // Include personal alphabetic words with high priority so user's custom words are swipeable
        // (skip structured email/phone tokens which are tap-completed rather than swiped)
        synchronized(personalLock) {
            for ((w, stat) in personalWords) {
                if (w !in blockedWords && !isStructuredPersonalToken(w)) {
                    combined[w] = stat.count * PERSONAL_WORD_FREQ_SCALE + 400_000
                }
            }
        }

        val count = min(limit, wArr.size)
        for (i in 0 until count) {
            val w = wArr[i]
            if (isBlocked(w)) continue
            combined[w] = max(combined[w] ?: 0, fArr[i])
        }

        return combined.entries
            .map { DictionaryEntry(it.key, it.value) }
            .sortedByDescending { it.frequency }
            .take(limit)
    }

    fun isBlocked(word: String): Boolean = synchronized(personalLock) {
        blockedWords.contains(word.lowercase())
    }

    /**
     * The user's personal-LM stat for [lower], or a synthetic stat for built-in
     * [SlangAllowlist] tokens (unless the user explicitly blocked them), so neither is ever
     * auto-replaced.
     */
    private fun personalOrAllowlistedStat(lower: String): PersonalWordStat? = synchronized(personalLock) {
        personalWords[lower] ?: if (SlangAllowlist.contains(lower) && lower !in blockedWords) SLANG_ALLOWLIST_STAT else null
    }

    fun isPersonalWord(word: String): Boolean = synchronized(personalLock) {
        personalWords.containsKey(word.trim().lowercase())
    }

    /**
     * Returns true if any learned structured personal token (email, phone number, etc.)
     * starts with [prefix] (e.g. `"j."` -> `"j.doe@example.com"`, `"9876"` -> `"9876543210"`).
     */
    fun hasStructuredPersonalPrefix(prefix: String): Boolean {
        val lower = prefix.trim().lowercase()
        if (lower.isEmpty()) return false
        return synchronized(personalLock) {
            personalWords.keys.any { pw ->
                pw !in blockedWords &&
                    isStructuredPersonalToken(pw) &&
                    pw.length > lower.length &&
                    pw.startsWith(lower)
            }
        }
    }

    fun isKnownWord(word: String): Boolean {
        val lower = word.lowercase()
        synchronized(personalLock) {
            if (personalWords.containsKey(lower)) return true
            if (blockedWords.contains(lower)) return false
        }
        return wordToId.containsKey(lower)
    }

    fun isBaseDictionaryWord(word: String): Boolean = wordToId.containsKey(word.lowercase())

    fun personalWordsSnapshot(): Map<String, PersonalWordStat> = synchronized(personalLock) {
        HashMap(personalWords)
    }

    private fun englishFrequencyOf(word: String): Int {
        val id = wordToId[word.lowercase()] ?: return 0
        return if (id < englishFrequencies.size) englishFrequencies[id] else 0
    }

    private fun isHinglishWord(word: String): Boolean {
        val id = wordToId[word.lowercase()] ?: return false
        return id < isHinglishWordFlags.size && isHinglishWordFlags[id]
    }

    private fun isBigramMatch(previousWord: String?, candidate: String): Boolean {
        val prev = previousWord?.trim()?.lowercase() ?: return false
        if (COMMON_BIGRAMS[prev]?.contains(candidate) == true) return true
        if (hinglishEnabled && HINGLISH_BIGRAMS[prev]?.contains(candidate) == true) return true
        return synchronized(personalLock) {
            (personalBigrams[prev]?.get(candidate)?.count ?: 0) > 0
        }
    }

    fun frequencyOf(word: String, nowMs: Long = System.currentTimeMillis()): Int {
        val lower = word.lowercase()
        val personalBoost = synchronized(personalLock) {
            val stat = personalWords[lower]
            if (stat != null) {
                (stat.count * recencyFactor(stat.lastUsedMs, nowMs) * PERSONAL_WORD_FREQ_SCALE).toInt()
            } else {
                0
            }
        }
        val base = wordToId[lower]?.let { frequencies[it] } ?: 0
        return base + personalBoost
    }

    fun loadPersonalData(
        savedWords: Map<String, PersonalWordStat>,
        savedBigrams: Map<String, Map<String, PersonalBigramStat>>,
        savedBlocked: Set<String> = emptySet(),
        replaceExisting: Boolean = false
    ) {
        synchronized(personalLock) {
            if (replaceExisting) {
                personalWords.clear()
                personalBigrams.clear()
                blockedWords.clear()
            }
            for (b in savedBlocked) {
                if (b !in personalWords) {
                    blockedWords.add(b)
                }
            }
            for ((w, stat) in savedWords) {
                if (w in blockedWords) continue
                val existing = personalWords[w]
                personalWords[w] = if (existing == null) {
                    stat
                } else {
                    PersonalWordStat(
                        count = max(existing.count, stat.count),
                        lastUsedMs = max(existing.lastUsedMs, stat.lastUsedMs),
                        explicitlyProtected = existing.explicitlyProtected || stat.explicitlyProtected
                    )
                }
            }
            for ((prev, nexts) in savedBigrams) {
                val targetMap = personalBigrams.getOrPut(prev) { HashMap() }
                for ((next, stat) in nexts) {
                    if (next in blockedWords) continue
                    val existing = targetMap[next]
                    targetMap[next] = if (existing == null) {
                        stat
                    } else {
                        PersonalBigramStat(
                            count = max(existing.count, stat.count),
                            lastUsedMs = max(existing.lastUsedMs, stat.lastUsedMs)
                        )
                    }
                }
            }
        }
    }

    data class PersonalDataSnapshot(
        val words: Map<String, PersonalWordStat>,
        val bigrams: Map<String, Map<String, PersonalBigramStat>>,
        val blocked: Set<String>
    )

    fun exportPersonalData(): PersonalDataSnapshot = synchronized(personalLock) {
        PersonalDataSnapshot(
            words = HashMap(personalWords),
            bigrams = personalBigrams.mapValues { HashMap(it.value) },
            blocked = HashSet(blockedWords)
        )
    }

    /**
     * Learns a committed word (or structured token like an email or phone number) and optional
     * previous-word bigram / trigram into the personal LM.
     * Any learned token is immediately available in memory and protected from future autocorrection.
     */
    fun learnWord(
        word: String,
        previousWord: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        explicitlyProtected: Boolean = false,
        prevPrevWord: String? = null
    ) {
        val cleaned = normalizeToken(word)
        val learnAsUnigram = isLearnableToken(cleaned) || (explicitlyProtected && isExplicitlyProtectableToken(cleaned))
        val learnAsBigramTarget = isLearnableBigramTarget(cleaned)
        if (!learnAsUnigram && !learnAsBigramTarget) return

        synchronized(personalLock) {
            if (learnAsUnigram) {
                blockedWords.remove(cleaned)
                val prevStat = personalWords[cleaned]
                personalWords[cleaned] = PersonalWordStat(
                    count = (prevStat?.count ?: 0) + 1,
                    lastUsedMs = nowMs,
                    explicitlyProtected = explicitlyProtected || (prevStat?.explicitlyProtected == true)
                )
            }

            if (learnAsBigramTarget && !isStructuredPersonalToken(cleaned)) {
                val prev = previousWord?.let { normalizeToken(it) }
                if (!prev.isNullOrEmpty() && isBigramContextToken(prev)) {
                    recordBigramLocked(prev, cleaned, nowMs)

                    val prevPrev = prevPrevWord?.let { normalizeToken(it) }
                    if (!prevPrev.isNullOrEmpty() && isBigramContextToken(prevPrev)) {
                        recordBigramLocked(trigramKey(prevPrev, prev), cleaned, nowMs)
                    }
                }
            }
        }
    }

    private fun recordBigramLocked(contextKey: String, nextWord: String, nowMs: Long) {
        val map = personalBigrams.getOrPut(contextKey) { HashMap() }
        val existing = map[nextWord]
        map[nextWord] = PersonalBigramStat(
            count = (existing?.count ?: 0) + 1,
            lastUsedMs = nowMs
        )
    }

    /**
     * Strictly protects a word or custom token from ever being autocorrected in the future
     * (invoked on backspace-undo after an autocorrection, verbatim left-slot tap, or Settings add).
     */
    fun protectWordFromAutocorrect(word: String, nowMs: Long = System.currentTimeMillis()) {
        val cleaned = normalizeToken(word)
        if (cleaned.isEmpty() || !isExplicitlyProtectableToken(cleaned)) return
        synchronized(personalLock) {
            blockedWords.remove(cleaned)
            val prev = personalWords[cleaned]
            personalWords[cleaned] = PersonalWordStat(
                count = max(2, (prev?.count ?: 0) + 1),
                lastUsedMs = nowMs,
                explicitlyProtected = true
            )
        }
    }

    /**
     * Removes a learned word (and suppresses unwanted predictions) when the user long-presses
     * a suggestion chip in the prediction bar.
     */
    fun forgetWord(word: String): Boolean {
        val cleaned = normalizeToken(word)
        if (cleaned.isEmpty()) return false
        synchronized(personalLock) {
            personalWords.remove(cleaned)
            personalBigrams.remove(cleaned)
            val trigramPrefix = "$cleaned$TRIGRAM_SEP"
            val trigramSuffix = "$TRIGRAM_SEP$cleaned"
            personalBigrams.keys.removeAll { it.startsWith(trigramPrefix) || it.endsWith(trigramSuffix) }
            for (nextMap in personalBigrams.values) {
                nextMap.remove(cleaned)
            }
            blockedWords.add(cleaned)
        }
        return true
    }

    fun personalWordCount(): Int = synchronized(personalLock) { personalWords.size }

    /** Returns all learned personal words sorted by usage count & recency for the Settings manager. */
    fun listPersonalWords(): List<Pair<String, PersonalWordStat>> = synchronized(personalLock) {
        personalWords.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, PersonalWordStat>> { it.value.count }
                    .thenByDescending { it.value.lastUsedMs }
            )
            .map { it.key to it.value }
    }

    fun clearPersonalDictionary() {
        synchronized(personalLock) {
            personalWords.clear()
            personalBigrams.clear()
            blockedWords.clear()
        }
    }

    /**
     * Computes SwiftKey 3-slot predictions + autocorrect candidate for an active composing word.
     *
     * STRICT PROTECTION RULE:
     * If the user has already typed & learned [rawInput] (or restored it via backspace-undo),
     * autocorrect will NEVER overwrite it!
     */
    fun suggestForComposing(
        rawInput: String,
        previousWord: String? = null,
        autocorrectEnabled: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        preferStructuredTokens: Boolean = false,
        prevPrevWord: String? = null
    ): PredictionBarSuggestions {
        if (rawInput.isEmpty()) {
            return suggestNextWords(
                previousWord = previousWord,
                capitalize = false,
                nowMs = nowMs,
                prevPrevWord = prevPrevWord
            )
        }
        val suggestions = computeSuggestionsForComposing(
            rawInput = rawInput,
            previousWord = previousWord,
            autocorrectEnabled = autocorrectEnabled,
            nowMs = nowMs,
            preferStructuredTokens = preferStructuredTokens,
            prevPrevWord = prevPrevWord
        )
        // Keep suggestions tappable for initials and deliberately mixed-case identifiers.
        // A capital at the start of a sentence alone is not a signal.
        val base = if (suggestions.autoApplyCenter && rawInput.length >= 2 &&
            rawInput.all { it.isLetter() } && (1 until rawInput.length).any { rawInput[it].isUpperCase() } &&
            (rawInput.length <= 5 || rawInput.any { it.isLowerCase() })
        ) suggestions.copy(autoApplyCenter = false) else suggestions
        if (looksLikeStructuredPrefix(rawInput.lowercase())) {
            return base
        }
        val emoji = EmojiCatalog.recommendForContext(
            composingWord = rawInput,
            centerSuggestion = base.center,
            previousWord = previousWord
        ).orEmpty()
        return if (emoji.isNotEmpty()) base.copy(emojiSuggestion = emoji) else base
    }

    private fun computeSuggestionsForComposing(
        rawInput: String,
        previousWord: String?,
        autocorrectEnabled: Boolean,
        nowMs: Long,
        preferStructuredTokens: Boolean,
        prevPrevWord: String?
    ): PredictionBarSuggestions {

        val lower = rawInput.lowercase()
        val personalStat = personalOrAllowlistedStat(lower)
        val prefixList = prefixCompletions(
            prefix = lower,
            limit = 6,
            nowMs = nowMs,
            previousWord = previousWord,
            prevPrevWord = prevPrevWord,
            preferStructuredTokens = preferStructuredTokens
        )

        // 0. Structured personal prefixes (emails like "a.", "a.n", "user@g" or phone numbers like "9891", "+9198"):
        // Never run English fuzzy autocorrect against structured tokens; surface matching learned
        // emails / phone numbers prominently for 1-tap insertion while keeping Space verbatim.
        val structuredPrefixes = prefixList.filter { isStructuredPersonalToken(it) }
        val isStructuredInput = looksLikeStructuredPrefix(lower) ||
            (preferStructuredTokens && structuredPrefixes.isNotEmpty())
        if (isStructuredInput) {
            if (personalStat != null) {
                val otherStructured = structuredPrefixes.filter { !it.equals(lower, ignoreCase = true) }
                return PredictionBarSuggestions(
                    left = otherStructured.getOrElse(0) { "" },
                    center = rawInput,
                    right = otherStructured.getOrElse(1) { "" },
                    autoApplyCenter = false
                )
            }
            val topStructured = structuredPrefixes.firstOrNull()
            if (topStructured != null) {
                return PredictionBarSuggestions(
                    left = rawInput,
                    center = topStructured,
                    right = structuredPrefixes.getOrElse(1) { "" },
                    autoApplyCenter = false
                )
            }
            return PredictionBarSuggestions(
                left = "",
                center = rawInput,
                right = "",
                autoApplyCenter = false
            )
        }

        // 1. STRICT PERSONAL PROTECTION: never autocorrect any word present in the user's personal LM!
        if (personalStat != null && (personalStat.explicitlyProtected || lower !in CONTRACTION_SHORTCUTS)) {
            val exactDisplay = formatKnownWordDisplay(rawInput, lower, personalStat.explicitlyProtected)
            val others = ArrayList<String>(4)
            AMBIGUOUS_CONTRACTIONS[lower]?.let { variant ->
                if (!isBlocked(variant)) others.add(applyCasing(rawInput, variant))
            }
            for (p in prefixList) {
                if (!p.equals(lower, ignoreCase = true)) {
                    val formatted = if (isStructuredPersonalToken(p)) p else applyCasing(rawInput, p)
                    if (others.none { it.equals(formatted, ignoreCase = true) }) {
                        others.add(formatted)
                    }
                }
                if (others.size >= 2) break
            }
            // Also include nearby fuzzy candidates in side slots if empty so the strip stays helpful
            if (others.size < 2 && lower.length >= 2 && isLoaded) {
                val edits = computeFuzzyCandidates(lower, previousWord, limit = 3, nowMs = nowMs)
                for (e in edits) {
                    val formatted = applyCasing(rawInput, e)
                    if (!formatted.equals(exactDisplay, ignoreCase = true) &&
                        others.none { it.equals(formatted, ignoreCase = true) }
                    ) {
                        others.add(formatted)
                    }
                    if (others.size >= 2) break
                }
            }
            return PredictionBarSuggestions(
                left = others.getOrElse(0) { "" },
                center = exactDisplay,
                right = others.getOrElse(1) { "" },
                autoApplyCenter = false // Strictly NEVER overwrite a learned personal word!
            )
        }

        // 2. Explicit contraction / pronoun capitalization shortcuts ("i" -> "I", "dont" -> "don't", "im" -> "I'm")
        val shortcut = CONTRACTION_SHORTCUTS[lower]
        if (shortcut != null && !isBlocked(shortcut)) {
            val cased = applyCasing(rawInput, shortcut)
            val prefixes = prefixList
                .map { if (isStructuredPersonalToken(it)) it else applyCasing(rawInput, it) }
                .filter { !it.equals(cased, ignoreCase = true) && !it.equals(rawInput, ignoreCase = true) }
            return PredictionBarSuggestions(
                left = rawInput,
                center = cased,
                right = prefixes.firstOrNull() ?: "",
                autoApplyCenter = autocorrectEnabled
            )
        }

        // 3. Known dictionary or Hinglish word (exact match)
        // NEVER short-circuit away fuzzy candidates: always compute keyboard-proximity neighbors so
        // rare-word fat-finger typos (e.g. "sire" -> "sure") autocorrect cleanly AND common exact words
        // still populate all 3 suggestion strip slots with completions + nearby alternatives!
        val exactKnown = isKnownWord(lower)
        val exactDisplay = formatKnownWordDisplay(rawInput, lower, explicitlyProtected = false)

        if (exactKnown) {
            val edits = if (lower.length >= 2) {
                autocorrectCandidates(lower, previousWord, limit = 4, nowMs = nowMs)
            } else {
                emptyList()
            }

            // Rare English exact-match autocorrect (e.g. "sire" [freq 7,909] -> "sure" [freq 709,390]):
            // Only triggers for rare non-Hinglish English words with an overwhelmingly more common
            // 1-edit adjacent-key or transposition neighbor (user can always tap left slot or Backspace to undo & protect).
            val rareOverride = findRareExactWordOverride(lower, edits, previousWord)
            if (rareOverride != null) {
                val centerDisplay = applyCasing(rawInput, rareOverride)
                val altCandidates = ArrayList<String>(4)
                for (e in edits) {
                    if (!e.equals(rareOverride, ignoreCase = true) && !e.equals(lower, ignoreCase = true)) {
                        altCandidates.add(applyCasing(rawInput, e))
                    }
                }
                for (p in prefixList) {
                    if (!p.equals(rareOverride, ignoreCase = true) &&
                        !p.equals(lower, ignoreCase = true) &&
                        altCandidates.none { it.equals(p, ignoreCase = true) }
                    ) {
                        altCandidates.add(if (isStructuredPersonalToken(p)) p else applyCasing(rawInput, p))
                    }
                }
                return PredictionBarSuggestions(
                    left = rawInput,
                    center = centerDisplay,
                    right = altCandidates.firstOrNull() ?: "",
                    autoApplyCenter = autocorrectEnabled
                )
            }

            val others = ArrayList<String>(4)
            AMBIGUOUS_CONTRACTIONS[lower]?.let { variant ->
                if (!isBlocked(variant)) others.add(applyCasing(rawInput, variant))
            }
            // Add top prefix completion first (if any), then top keyboard-proximity edit, then remaining
            val nonExactPrefixes = prefixList.filter { !it.equals(lower, ignoreCase = true) }
            nonExactPrefixes.firstOrNull()?.let { p ->
                val formatted = if (isStructuredPersonalToken(p)) p else applyCasing(rawInput, p)
                if (others.none { it.equals(formatted, ignoreCase = true) }) {
                    others.add(formatted)
                }
            }
            for (e in edits) {
                if (others.size >= 2) break
                val formatted = applyCasing(rawInput, e)
                if (!formatted.equals(exactDisplay, ignoreCase = true) &&
                    others.none { it.equals(formatted, ignoreCase = true) }
                ) {
                    others.add(formatted)
                }
            }
            for (p in nonExactPrefixes) {
                if (others.size >= 2) break
                val formatted = if (isStructuredPersonalToken(p)) p else applyCasing(rawInput, p)
                if (others.none { it.equals(formatted, ignoreCase = true) }) {
                    others.add(formatted)
                }
            }
            val shouldAutoApply = autocorrectEnabled && exactDisplay != rawInput
            return PredictionBarSuggestions(
                left = others.getOrElse(0) { "" },
                center = exactDisplay,
                right = others.getOrElse(1) { "" },
                autoApplyCenter = shouldAutoApply
            )
        }

        // 4. Unknown/misspelled word -> combine autocorrect edits + personal & dictionary prefix completions
        val corrections = autocorrectCandidates(lower, previousWord, limit = 4, nowMs = nowMs)
        val topCorrection = corrections.firstOrNull()
        val topPrefix = prefixList.firstOrNull()
        val topPersonalPrefix = prefixList.firstOrNull { isPersonalWord(it) && !it.equals(lower, ignoreCase = true) }
        val topPrefixIsPersonalOov = topPrefix != null &&
            isPersonalWord(topPrefix) &&
            !wordToId.containsKey(topPrefix)

        val chosenCenterLower = when {
            topPrefixIsPersonalOov && lower.length >= 2 && (
                topCorrection == null ||
                    isStructuredPersonalToken(topPrefix!!) ||
                    editDistanceScore(lower, topCorrection) > 0.85f ||
                    lower.length >= 4
                ) -> topPrefix!!
            topCorrection != null -> {
                if (topPrefix != null &&
                    topPrefix.length - lower.length <= 3 &&
                    editDistanceScore(lower, topCorrection) > 1.35f &&
                    frequencyOf(topPrefix, nowMs) > frequencyOf(topCorrection, nowMs) * 4
                ) {
                    topPrefix
                } else {
                    topCorrection
                }
            }
            topPrefix != null -> topPrefix
            else -> null
        }

        if (chosenCenterLower == null) {
            return PredictionBarSuggestions(
                left = "",
                center = rawInput,
                right = "",
                autoApplyCenter = false
            )
        }

        val centerDisplay = if (isStructuredPersonalToken(chosenCenterLower)) {
            chosenCenterLower
        } else {
            applyCasing(rawInput, chosenCenterLower)
        }
        val altCandidates = ArrayList<String>(4)
        // Always guarantee a matching learned personal prefix appears in a visible slot
        if (topPersonalPrefix != null && !topPersonalPrefix.equals(chosenCenterLower, ignoreCase = true)) {
            altCandidates.add(
                if (isStructuredPersonalToken(topPersonalPrefix)) topPersonalPrefix else applyCasing(rawInput, topPersonalPrefix)
            )
        }
        for (c in corrections) {
            if (!c.equals(chosenCenterLower, ignoreCase = true) &&
                altCandidates.none { it.equals(c, ignoreCase = true) }
            ) {
                altCandidates.add(applyCasing(rawInput, c))
            }
        }
        for (p in prefixList) {
            if (!p.equals(chosenCenterLower, ignoreCase = true) &&
                altCandidates.none { it.equals(p, ignoreCase = true) }
            ) {
                altCandidates.add(if (isStructuredPersonalToken(p)) p else applyCasing(rawInput, p))
            }
        }

        val centerIsCorrection = topCorrection != null && chosenCenterLower.equals(topCorrection, ignoreCase = true)
        val shouldAutoApply = autocorrectEnabled &&
            lower.length >= 2 &&
            !isStructuredPersonalToken(chosenCenterLower) && (
                centerIsCorrection ||
                    (!topPrefixIsPersonalOov && topPrefix != null && topPrefix.length - lower.length <= 2 && frequencyOf(topPrefix, nowMs) >= 200_000)
                )

        return PredictionBarSuggestions(
            left = rawInput, // Verbatim typed spelling always 1-tap away on left slot
            center = centerDisplay,
            right = altCandidates.firstOrNull() ?: "",
            autoApplyCenter = shouldAutoApply
        )
    }

    private fun findRareExactWordOverride(
        lower: String,
        edits: List<String>,
        previousWord: String?
    ): String? {
        if (lower.length < 3 || edits.isEmpty() || isHinglishWord(lower)) return null
        val enFreq = englishFrequencyOf(lower)
        if (enFreq <= 0 || enFreq > RARE_EXACT_WORD_MAX_FREQ) return null

        val topEdit = edits.first()
        if (topEdit.length != lower.length || isBlocked(topEdit)) return null
        val candEnFreq = englishFrequencyOf(topEdit)
        if (candEnFreq < 100_000) return null

        val ed = editDistanceScore(lower, topEdit)
        val sameStartOrSwap = (lower[0] == topEdit[0]) ||
            (lower.length >= 3 && lower[0] == topEdit[1] && lower[1] == topEdit[0])
        val strongPrior = sameStartOrSwap &&
            ed <= 0.40f &&
            candEnFreq >= RARE_EXACT_OVERRIDE_MIN_CAND_FREQ &&
            candEnFreq >= enFreq * RARE_EXACT_OVERRIDE_MIN_RATIO
        val contextPrior = ed <= 0.45f &&
            isBigramMatch(previousWord, topEdit) &&
            candEnFreq >= enFreq * 25

        return if (strongPrior || contextPrior) topEdit else null
    }

    /**
     * Direct autocorrect helper returning top [limit] corrected words for [typo].
     */
    fun autocorrectCandidates(
        typo: String,
        previousWord: String? = null,
        limit: Int = 3,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> {
        val lower = typo.trim().lowercase()
        if (lower.isEmpty() || lower.length > 24) return emptyList()

        // If user explicitly learned/protected this exact word, don't suggest overwriting it
        val personalStat = personalOrAllowlistedStat(lower)
        if (personalStat != null && (personalStat.explicitlyProtected || lower !in CONTRACTION_SHORTCUTS)) {
            return emptyList()
        }

        CONTRACTION_SHORTCUTS[lower]?.let { shortcut ->
            if (!isBlocked(shortcut)) return listOf(shortcut)
        }

        return computeFuzzyCandidates(lower, previousWord, limit, nowMs)
    }

    /**
     * Direct autocorrect helper returning top [limit] corrected words with scores (lower score = stronger match).
     */
    fun autocorrectCandidatesWithScores(
        typo: String,
        previousWord: String? = null,
        limit: Int = 3,
        nowMs: Long = System.currentTimeMillis()
    ): List<ScoredDictCandidate> {
        val lower = typo.trim().lowercase()
        if (lower.isEmpty() || lower.length > 24) return emptyList()

        val personalStat = personalOrAllowlistedStat(lower)
        if (personalStat != null && (personalStat.explicitlyProtected || lower !in CONTRACTION_SHORTCUTS)) {
            return emptyList()
        }

        CONTRACTION_SHORTCUTS[lower]?.let { shortcut ->
            if (!isBlocked(shortcut)) return listOf(ScoredDictCandidate(shortcut, 0f))
        }

        return computeFuzzyCandidatesWithScores(lower, previousWord, limit, nowMs)
    }

    /**
     * Builds up to 3 scored candidate entries for training logs from the active prediction bar
     * suggestions and fuzzy autocorrect scores.
     */
    fun topScoredCandidatesForLog(
        rawInput: String,
        suggestions: PredictionBarSuggestions,
        previousWord: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): List<ScoredDictCandidate> {
        val out = ArrayList<ScoredDictCandidate>(3)
        val fuzzyMap = if (rawInput.length >= 2) {
            autocorrectCandidatesWithScores(rawInput, previousWord, limit = 4, nowMs = nowMs)
                .associate { it.word.lowercase() to it.score }
        } else {
            emptyMap()
        }

        fun addCandidate(word: String, fallbackRankScore: Float) {
            val cleaned = word.trim()
            if (cleaned.isEmpty() || out.size >= 3) return
            if (out.any { it.word.equals(cleaned, ignoreCase = true) }) return
            val lower = cleaned.lowercase()
            val score = fuzzyMap[lower] ?: run {
                val freq = frequencyOf(lower, nowMs)
                if (freq > 0) {
                    (ln(freq.toDouble() + 1.0)).toFloat()
                } else {
                    fallbackRankScore
                }
            }
            out.add(ScoredDictCandidate(cleaned, score))
        }

        // Order: center (#1), left (#2), right (#3), then any remaining top fuzzy candidates
        addCandidate(suggestions.center, 1.0f)
        addCandidate(suggestions.left, 0.5f)
        addCandidate(suggestions.right, 0.25f)
        for ((w, s) in fuzzyMap) {
            if (out.size >= 3) break
            if (out.none { it.word.equals(w, ignoreCase = true) }) {
                out.add(ScoredDictCandidate(w, s))
            }
        }
        return out
    }

    private fun computeFuzzyCandidates(
        lower: String,
        previousWord: String?,
        limit: Int,
        nowMs: Long
    ): List<String> = computeFuzzyCandidatesWithScores(lower, previousWord, limit, nowMs).map { it.word }

    private fun computeFuzzyCandidatesWithScores(
        lower: String,
        previousWord: String?,
        limit: Int,
        nowMs: Long
    ): List<ScoredDictCandidate> {
        if (!isLoaded) return emptyList()
        val costs = spatialCostProvider

        val candidateIds = HashSet<Int>(64)
        // 1. Direct edit-distance-1 lookups in O(L) HashMap probes (sub-0.1ms)
        collectDirectEdit1(lower, candidateIds)

        // 1b. Collapsed repeated-letter probes (catches "sttill"->"still", "spacces"->"spaces",
        //     "autocrrecct"->"autocorrect", "helllooo"->"hello" in O(L) regardless of candidate count!)
        collectCollapsedDuplicateCandidates(lower, candidateIds)

        // 2. Fast QWERTY-proximity same-length spatial scan (catches multi-key fat-fingers + transpositions
        //    like "ibyl" -> "only", "lartyl" -> "partly", "disavke" -> "disable", "dk" -> "do", "yku" -> "you" in <0.5ms!)
        if (lower.length in 2..MAX_SPATIAL_LEN) {
            val spatialBudget = if (lower.length <= 4) 1.55f else 1.85f
            val bucket = wordsByLength[lower.length]
            val wArr = words
            for (id in bucket) {
                val cand = wArr[id]
                if (cand != lower && fastSameLengthSpatialCost(lower, cand, spatialBudget) <= spatialBudget) {
                    candidateIds.add(id)
                }
            }
        }

        // 3. SymSpell delete-1 index probes (finds 1-edit insertions/deletions AND 2-edit typos/transpositions)
        if (lower.length >= 3) {
            delete1Index[lower]?.let { ids -> for (id in ids) candidateIds.add(id) }

            val sb = StringBuilder(lower.length - 1)
            for (i in lower.indices) {
                sb.setLength(0)
                sb.append(lower, 0, i)
                sb.append(lower, i + 1, lower.length)
                val del = sb.toString()
                wordToId[del]?.let { candidateIds.add(it) }
                delete1Index[del]?.let { ids -> for (id in ids) candidateIds.add(id) }
            }
        }

        if (lower.length in 5..15 && candidateIds.size < 20) {
            val sb = StringBuilder(lower.length - 2)
            for (i in 0 until lower.length) {
                for (j in i + 1 until lower.length) {
                    sb.setLength(0)
                    sb.append(lower, 0, i)
                    sb.append(lower, i + 1, j)
                    sb.append(lower, j + 1, lower.length)
                    val del2 = sb.toString()
                    delete1Index[del2]?.let { ids ->
                        for (id in ids) candidateIds.add(id)
                    }
                }
            }
        }

        val prevLower = previousWord?.trim()?.lowercase()
        val prevIsHinglish = prevLower != null && isHinglishWord(prevLower) && englishFrequencyOf(prevLower) == 0
        val prevPersonalBigrams = synchronized(personalLock) {
            if (prevLower != null) personalBigrams[prevLower]?.let { HashMap(it) } else null
        }
        val blockedSnapshot = synchronized(personalLock) { HashSet(blockedWords) }

        val scored = ArrayList<Pair<String, Double>>(candidateIds.size + 4)
        val maxAllowedEdit = when {
            lower.length <= 2 -> 0.95f
            lower.length <= 4 -> 1.55f
            lower.length <= 7 -> 2.05f
            else -> 2.55f
        }

        for (id in candidateIds) {
            val cand = words[id]
            if (cand == lower || cand in blockedSnapshot) continue
            if (abs(cand.length - lower.length) > 2) continue
            val ed = editDistanceScore(lower, cand)
            if (ed > maxAllowedEdit) continue
            val rankEd = personalRankEdit(lower, cand, ed, costs)
            val rawFreq = frequencies[id]
            val isHinglishOnly = id < isHinglishWordFlags.size && isHinglishWordFlags[id] &&
                (id < englishFrequencies.size && englishFrequencies[id] == 0)
            val effectiveFreq = if (isHinglishOnly && !prevIsHinglish) {
                min(rawFreq, HINGLISH_ONLY_ENGLISH_CTX_CAP)
            } else {
                rawFreq
            }
            val score = scoreAutocorrectCandidate(lower, cand, rankEd, effectiveFreq, prevLower, prevPersonalBigrams, nowMs)
            scored.add(cand to score)
        }

        synchronized(personalLock) {
            for ((pw, stat) in personalWords) {
                if (pw == lower || pw in blockedSnapshot || isStructuredPersonalToken(pw) || abs(pw.length - lower.length) > 2) continue
                val ed = editDistanceScore(lower, pw)
                if (ed <= maxAllowedEdit) {
                    val freq = (stat.count * recencyFactor(stat.lastUsedMs, nowMs) * PERSONAL_WORD_FREQ_SCALE).toInt()
                    val rankEd = personalRankEdit(lower, pw, ed, costs)
                    val score = scoreAutocorrectCandidate(lower, pw, rankEd, freq, prevLower, prevPersonalBigrams, nowMs)
                    scored.add(pw to score)
                }
            }
        }

        scored.sortBy { it.second }
        val result = ArrayList<ScoredDictCandidate>(limit)
        for ((w, sc) in scored) {
            if (result.none { it.word == w }) {
                result.add(ScoredDictCandidate(w, sc.toFloat()))
                if (result.size >= limit) break
            }
        }
        return result
    }

    private fun collectCollapsedDuplicateCandidates(word: String, out: HashSet<Int>) {
        if (word.length < 3) return
        var hasRepeat = false
        for (i in 1 until word.length) {
            if (word[i] == word[i - 1]) {
                hasRepeat = true
                break
            }
        }
        if (!hasRepeat) return

        // 1. Collapse all repeated-letter runs to max 1 char ("stttill" -> "stil" -> matches "still" via delete1Index)
        val allSingle = StringBuilder(word.length)
        for (i in word.indices) {
            if (i == 0 || word[i] != word[i - 1]) {
                allSingle.append(word[i])
            }
        }
        val singleStr = allSingle.toString()
        if (singleStr != word) {
            wordToId[singleStr]?.let { out.add(it) }
            delete1Index[singleStr]?.let { ids -> for (id in ids) out.add(id) }
        }

        // 2. Collapse each repeated-letter position individually ("autocrrecct" -> "autocrrect" -> delete1Index -> "autocorrect")
        val sb = StringBuilder(word.length)
        for (i in 1 until word.length) {
            if (word[i] == word[i - 1]) {
                sb.setLength(0)
                sb.append(word, 0, i)
                sb.append(word, i + 1, word.length)
                val collapsedOnce = sb.toString()
                wordToId[collapsedOnce]?.let { out.add(it) }
                delete1Index[collapsedOnce]?.let { ids -> for (id in ids) out.add(id) }
            }
        }
    }

    /**
     * Top-K prefix completions blending personal LM (weighted by frequency, recency, and bigram/trigram context)
     * with English + Hinglish frequency dictionaries.
     */
    fun prefixCompletions(
        prefix: String,
        limit: Int = 4,
        nowMs: Long = System.currentTimeMillis(),
        previousWord: String? = null,
        prevPrevWord: String? = null,
        preferStructuredTokens: Boolean = false
    ): List<String> {
        val lower = prefix.trim().lowercase()
        if (lower.isEmpty()) return emptyList()

        val prevLower = previousWord?.let { normalizeToken(it) }?.ifEmpty { null }
        val prevPrevLower = prevPrevWord?.let { normalizeToken(it) }?.ifEmpty { null }
        val result = ArrayList<Pair<String, Double>>(limit + 8)
        val blockedSnapshot = synchronized(personalLock) {
            val bigramMap = prevLower?.let { personalBigrams[it] }
            val trigramMap = if (prevLower != null && prevPrevLower != null) {
                personalBigrams[trigramKey(prevPrevLower, prevLower)]
            } else {
                null
            }
            for ((pw, stat) in personalWords) {
                if (pw.startsWith(lower) && pw !in blockedWords) {
                    val recency = recencyFactor(stat.lastUsedMs, nowMs)
                    var eff = if (isStructuredPersonalToken(pw)) {
                        if (lower.length >= 2 || preferStructuredTokens || looksLikeStructuredPrefix(lower)) {
                            PERSONAL_STRUCTURED_BASE + stat.count * recency * PERSONAL_STRUCTURED_WEIGHT
                        } else {
                            // Don't hijack single-letter English typing ("a") in regular prose fields
                            stat.count * recency * 500_000.0
                        }
                    } else if (stat.explicitlyProtected || !wordToId.containsKey(pw)) {
                        val base = if (stat.explicitlyProtected) PERSONAL_PROTECTED_PREFIX_BASE else PERSONAL_OOV_PREFIX_BASE
                        base + stat.count * recency * PERSONAL_OOV_PREFIX_WEIGHT
                    } else {
                        val dictFreq = wordToId[pw]?.let { frequencies[it].toDouble() } ?: 0.0
                        dictFreq + stat.count * recency * PERSONAL_KNOWN_PREFIX_WEIGHT + 1_000_000.0
                    }

                    val triStat = trigramMap?.get(pw)
                    if (triStat != null && triStat.count > 0) {
                        eff += PERSONAL_TRIGRAM_PREFIX_BOOST * ln(triStat.count * recencyFactor(triStat.lastUsedMs, nowMs) + 1.0)
                    } else {
                        val biStat = bigramMap?.get(pw)
                        if (biStat != null && biStat.count > 0) {
                            eff += PERSONAL_BIGRAM_PREFIX_BOOST * ln(biStat.count * recencyFactor(biStat.lastUsedMs, nowMs) + 1.0)
                        }
                    }
                    result.add(pw to eff)
                }
            }
            // Also include contextual bigram/trigram numeric address targets (e.g. "Sector " + "6" -> "62")
            if (bigramMap != null) {
                for ((cand, stat) in bigramMap) {
                    if (cand.startsWith(lower) && cand !in blockedWords && cand !in personalWords) {
                        val eff = PERSONAL_BIGRAM_PREFIX_BOOST * ln(stat.count * recencyFactor(stat.lastUsedMs, nowMs) + 1.0)
                        result.add(cand to eff)
                    }
                }
            }
            if (trigramMap != null) {
                for ((cand, stat) in trigramMap) {
                    if (cand.startsWith(lower) && cand !in blockedWords && cand !in personalWords) {
                        val eff = PERSONAL_TRIGRAM_PREFIX_BOOST * ln(stat.count * recencyFactor(stat.lastUsedMs, nowMs) + 1.0)
                        result.add(cand to eff)
                    }
                }
            }
            HashSet(blockedWords)
        }

        if (isLoaded) {
            var node: TrieNode? = trieRoot
            val depth = min(lower.length, MAX_TRIE_DEPTH)
            for (i in 0 until depth) {
                val idx = charToTrieIndex(lower[i])
                if (idx < 0) {
                    node = null
                    break
                }
                node = node?.children?.get(idx)
                if (node == null) break
            }

            if (node != null) {
                for (k in 0 until node.topCount) {
                    val id = node.topWordIds[k]
                    val w = words[id]
                    if (w.startsWith(lower) && w !in blockedSnapshot) {
                        result.add(w to frequencies[id].toDouble())
                    }
                }
            }
        }

        result.sortByDescending { it.second }
        val dedup = ArrayList<String>(limit)
        for ((w, _) in result) {
            if (dedup.none { it == w }) {
                dedup.add(w)
                if (dedup.size >= limit) break
            }
        }
        return dedup
    }

    /**
     * Suggests next words when composing buffer is empty (after space or start of input),
     * ranking learned personal trigrams and bigrams weighted by frequency + recency ahead of static priors.
     */
    fun suggestNextWords(
        previousWord: String?,
        capitalize: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        prevPrevWord: String? = null
    ): PredictionBarSuggestions {
        val prev = previousWord?.let { normalizeToken(it) }?.ifEmpty { null }
        val prevPrev = prevPrevWord?.let { normalizeToken(it) }?.ifEmpty { null }
        val list = ArrayList<String>(3)
        val blockedSnapshot = synchronized(personalLock) { HashSet(blockedWords) }

        if (!prev.isNullOrEmpty()) {
            // 1a. Personal learned trigrams (exact 2-word context, e.g. "flat 402" -> "green")
            if (!prevPrev.isNullOrEmpty()) {
                val trigramNext = synchronized(personalLock) {
                    personalBigrams[trigramKey(prevPrev, prev)]?.entries
                        ?.filter { it.key !in blockedWords }
                        ?.sortedByDescending { (_, stat) ->
                            stat.count.toDouble() * recencyFactor(stat.lastUsedMs, nowMs)
                        }
                        ?.take(3)
                        ?.map { it.key }
                        ?: emptyList()
                }
                for (w in trigramNext) {
                    if (list.size < 3 && list.none { it.equals(w, ignoreCase = true) }) {
                        list.add(w)
                    }
                }
            }

            // 1b. Personal learned bigrams weighted by frequency * recency
            if (list.size < 3) {
                val personalNext = synchronized(personalLock) {
                    personalBigrams[prev]?.entries
                        ?.filter { it.key !in blockedWords }
                        ?.sortedByDescending { (_, stat) ->
                            stat.count.toDouble() * recencyFactor(stat.lastUsedMs, nowMs)
                        }
                        ?.take(3)
                        ?.map { it.key }
                        ?: emptyList()
                }
                for (w in personalNext) {
                    if (list.size < 3 && list.none { it.equals(w, ignoreCase = true) }) {
                        list.add(w)
                    }
                }
            }

            // 2. Built-in Hinglish conversational bigrams (when enabled)
            if (hinglishEnabled && list.size < 3) {
                HINGLISH_BIGRAMS[prev]?.forEach { w ->
                    if (list.size < 3 && w !in blockedSnapshot && list.none { it.equals(w, ignoreCase = true) }) {
                        list.add(w)
                    }
                }
            }

            // 3. Built-in English conversational bigrams
            if (list.size < 3) {
                COMMON_BIGRAMS[prev]?.forEach { w ->
                    if (list.size < 3 && w !in blockedSnapshot && list.none { it.equals(w, ignoreCase = true) }) {
                        list.add(w)
                    }
                }
            }
        } else {
            // Start of field: also surface user's top recent personal starters if frequent
            val topPersonal = synchronized(personalLock) {
                personalWords.entries
                    .filter { it.value.count >= 3 && it.key !in blockedWords && !isStructuredPersonalToken(it.key) }
                    .sortedByDescending { it.value.count * recencyFactor(it.value.lastUsedMs, nowMs) }
                    .take(1)
                    .map { it.key }
            }
            list.addAll(topPersonal)
        }

        val defaults = if (prev.isNullOrEmpty()) STARTER_WORDS else FALLBACK_NEXT_WORDS
        for (w in defaults) {
            if (list.size >= 3) break
            if (w.lowercase() !in blockedSnapshot && list.none { it.equals(w, ignoreCase = true) }) {
                list.add(w)
            }
        }

        fun fmt(s: String): String {
            val base = if (s == "i" || s.startsWith("i'")) s.replaceFirstChar { it.uppercaseChar() } else s
            return if (capitalize) base.replaceFirstChar { it.uppercaseChar() } else base
        }

        // SwiftKey slot order: 2nd best on left, #1 best in center, 3rd best on right
        val best = list.getOrElse(0) { "" }.let { if (it.isNotEmpty()) fmt(it) else "" }
        val second = list.getOrElse(1) { "" }.let { if (it.isNotEmpty()) fmt(it) else "" }
        val third = list.getOrElse(2) { "" }.let { if (it.isNotEmpty()) fmt(it) else "" }
        return PredictionBarSuggestions(
            left = second,
            center = best,
            right = third,
            autoApplyCenter = false,
            emojiSuggestion = EmojiCatalog.recommendForWord(prev).orEmpty()
        )
    }

    private fun collectDirectEdit1(word: String, out: HashSet<Int>) {
        val len = word.length
        val sb = StringBuilder(len + 1)

        if (len > 1) {
            for (i in 0 until len) {
                sb.setLength(0)
                sb.append(word, 0, i)
                sb.append(word, i + 1, len)
                wordToId[sb.toString()]?.let { out.add(it) }
            }
        }

        if (len >= 2) {
            val arr = word.toCharArray()
            for (i in 0 until len - 1) {
                if (arr[i] == arr[i + 1]) continue
                val tmp = arr[i]
                arr[i] = arr[i + 1]
                arr[i + 1] = tmp
                wordToId[String(arr)]?.let { out.add(it) }
                arr[i + 1] = arr[i]
                arr[i] = tmp
            }
        }

        val arr = word.toCharArray()
        for (i in 0 until len) {
            val orig = arr[i]
            for (c in 'a'..'z') {
                if (c == orig) continue
                arr[i] = c
                wordToId[String(arr)]?.let { out.add(it) }
            }
            arr[i] = orig
        }

        for (i in 0..len) {
            for (c in 'a'..'z') {
                sb.setLength(0)
                sb.append(word, 0, i)
                sb.append(c)
                sb.append(word, i, len)
                wordToId[sb.toString()]?.let { out.add(it) }
            }
            if (i in 1 until len) {
                sb.setLength(0)
                sb.append(word, 0, i)
                sb.append('\'')
                sb.append(word, i, len)
                wordToId[sb.toString()]?.let { out.add(it) }
            }
        }
    }

    private fun scoreAutocorrectCandidate(
        input: String,
        candidate: String,
        editScore: Float,
        frequency: Int,
        previousWord: String?,
        prevPersonalBigrams: Map<String, PersonalBigramStat>?,
        nowMs: Long
    ): Double {
        val logFreq = ln(frequency.coerceAtLeast(1).toDouble() + 1.0)
        var score = editScore * 4.6 - logFreq * 0.48

        if (input[0] == candidate[0]) {
            score -= 0.72
        } else if (QwertyGeometry.distance(input[0], candidate[0]) <= 1.55f) {
            score -= 0.30
        }

        if (input[input.lastIndex] == candidate[candidate.lastIndex]) {
            score -= 0.25
        }

        if (input.length == candidate.length) {
            score -= 0.30
        }

        if (previousWord != null) {
            val builtIn = COMMON_BIGRAMS[previousWord]
            if (builtIn != null && builtIn.contains(candidate)) {
                score -= 1.2
            }
            if (hinglishEnabled) {
                val hiBuiltIn = HINGLISH_BIGRAMS[previousWord]
                if (hiBuiltIn != null && hiBuiltIn.contains(candidate)) {
                    score -= 1.2
                }
            }
            val pStat = prevPersonalBigrams?.get(candidate)
            if (pStat != null && pStat.count > 0) {
                val weighted = pStat.count * recencyFactor(pStat.lastUsedMs, nowMs)
                score -= min(2.4, 0.75 * ln(weighted + 1.0))
            }
        }
        return score
    }

    companion object {
        private val SLANG_ALLOWLIST_STAT = PersonalWordStat(count = 1, lastUsedMs = 0L, explicitlyProtected = false)
        private const val TRIE_ALPHABET_SIZE = 27 // 'a'..'z' + '\''
        private const val TRIE_TOP_K = 6
        private const val MAX_TRIE_DEPTH = 10
        private const val DELETE_INDEX_WORD_LIMIT = 26_000
        private const val DELETE_BUCKET_MAX = 4
        private const val SPATIAL_SCAN_WORD_LIMIT = 28_000
        private const val MAX_SPATIAL_LEN = 12
        private const val HINGLISH_TIER1_FREQ = 120_000
        private const val HINGLISH_TIER2_FREQ = 35_000
        private const val HINGLISH_ONLY_ENGLISH_CTX_CAP = 45_000
        private const val RARE_EXACT_WORD_MAX_FREQ = 8_500
        private const val RARE_EXACT_OVERRIDE_MIN_CAND_FREQ = 400_000
        private const val RARE_EXACT_OVERRIDE_MIN_RATIO = 80
        private const val PERSONAL_WORD_FREQ_SCALE = 180_000
        private const val PERSONAL_STRUCTURED_BASE = 35_000_000.0
        private const val PERSONAL_STRUCTURED_WEIGHT = 5_000_000.0
        private const val PERSONAL_PROTECTED_PREFIX_BASE = 8_000_000.0
        private const val PERSONAL_OOV_PREFIX_BASE = 4_500_000.0
        private const val PERSONAL_OOV_PREFIX_WEIGHT = 1_500_000.0
        private const val PERSONAL_KNOWN_PREFIX_WEIGHT = 600_000.0
        private const val PERSONAL_BIGRAM_PREFIX_BOOST = 12_000_000.0
        private const val PERSONAL_TRIGRAM_PREFIX_BOOST = 18_000_000.0
        internal const val TRIGRAM_SEP = "\u001F"
        private const val MILLIS_PER_DAY = 86_400_000.0

        internal fun normalizeToken(token: String): String =
            token.trim().replace('\u2019', '\'').lowercase()

        internal fun trigramKey(prevPrev: String, prev: String): String =
            "$prevPrev$TRIGRAM_SEP$prev"

        internal fun isEmailToken(token: String): Boolean {
            if (token.length !in 5..80) return false
            val atIdx = token.indexOf('@')
            if (atIdx <= 0 || atIdx != token.lastIndexOf('@') || atIdx >= token.length - 3) return false
            val local = token.substring(0, atIdx)
            val domain = token.substring(atIdx + 1)
            if (local.first() !in 'a'..'z' && local.first() !in '0'..'9') return false
            if (local.last() !in 'a'..'z' && local.last() !in '0'..'9') return false
            if (local.contains("..")) return false
            if (!local.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '_' || it == '-' || it == '+' }) {
                return false
            }
            val lastDot = domain.lastIndexOf('.')
            if (lastDot <= 0 || lastDot >= domain.length - 2) return false
            if (domain.first() == '.' || domain.first() == '-' || domain.contains("..")) return false
            if (!domain.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }) return false
            val tld = domain.substring(lastDot + 1)
            return tld.length >= 2 && tld.all { it in 'a'..'z' }
        }

        internal fun isPhoneOrNumericToken(token: String): Boolean {
            if (token.length !in 6..20) return false
            val start = if (token[0] == '+') 1 else 0
            if (start >= token.length) return false
            var digits = 0
            var prevWasHyphen = false
            for (i in start until token.length) {
                val ch = token[i]
                when {
                    ch in '0'..'9' -> {
                        digits++
                        prevWasHyphen = false
                    }
                    ch == '-' && digits > 0 && i < token.lastIndex && !prevWasHyphen -> {
                        prevWasHyphen = true
                    }
                    else -> return false
                }
            }
            return digits in 6..15
        }

        internal fun isStructuredPersonalToken(token: String): Boolean =
            isEmailToken(token) || isPhoneOrNumericToken(token)

        internal fun looksLikeStructuredPrefix(lower: String): Boolean {
            if (lower.isEmpty()) return false
            if (lower.any { it == '.' || it == '@' || it == '_' || it == '+' }) return true
            if (lower[0].isDigit()) return true
            return false
        }

        internal fun isStandardWordToken(token: String): Boolean {
            if (token.length !in 2..48) return false
            if (token.first() == '-' || token.last() == '-' || token.contains("--")) return false
            return token.all { it in 'a'..'z' || it in '0'..'9' || it == '\'' || it == '-' } &&
                token.any { it in 'a'..'z' }
        }

        internal fun isLearnableToken(token: String): Boolean =
            isStandardWordToken(token) || isStructuredPersonalToken(token)

        internal fun isBigramContextToken(token: String): Boolean =
            isStandardWordToken(token) || (token.length in 1..6 && token.all { it in '0'..'9' })

        internal fun isLearnableBigramTarget(token: String): Boolean =
            isStandardWordToken(token) || (token.length in 1..6 && token.all { it in '0'..'9' })

        internal fun isExplicitlyProtectableToken(token: String): Boolean {
            if (token.length !in 1..80) return false
            if (isLearnableToken(token)) return true
            return token.all {
                it in 'a'..'z' || it in '0'..'9' ||
                    it == '\'' || it == '.' || it == '@' || it == '_' || it == '-' || it == '+'
            } && token.any { it in 'a'..'z' || it in '0'..'9' }
        }

        /**
         * Edit score used only for ranking candidates that already passed the base-cost gate:
         * personal key-confusion costs re-rank (e.g. "jt" prefers "it" over "at" for a user who
         * often hits `j` for `i`) without ever making autocorrect fire on more words.
         */
        private fun personalRankEdit(typed: String, cand: String, baseEdit: Float, costs: SpatialCostProvider?): Float =
            if (costs == null) baseEdit else minOf(baseEdit, editDistanceScore(typed, cand, costs))

        private fun substitutionCost(typed: Char, intended: Char, costs: SpatialCostProvider?): Float {
            val base = QwertyGeometry.substitutionCost(typed, intended)
            return costs?.substitutionCost(typed, intended, base) ?: base
        }

        private fun fastSameLengthSpatialCost(
            a: String,
            b: String,
            limit: Float,
            costs: SpatialCostProvider? = null
        ): Float {
            val n = a.length
            var cost = 0f
            var i = 0
            while (i < n) {
                val ca = a[i]
                val cb = b[i]
                if (ca == cb) {
                    i++
                    continue
                }
                if (i + 1 < n && ca == b[i + 1] && a[i + 1] == cb) {
                    cost += 0.35f
                    i += 2
                } else {
                    cost += substitutionCost(ca, cb, costs)
                    i++
                }
                if (cost > limit) return 99f
            }
            return cost
        }

        private fun charToTrieIndex(c: Char): Int = when {
            c in 'a'..'z' -> c - 'a'
            c == '\'' -> 26
            else -> -1
        }

        /**
         * Smooth frequency+recency decay multiplier: recently typed words/bigrams receive
         * up to 2.8x boost, gracefully decaying toward 1.0x over ~2–4 weeks.
         */
        internal fun recencyFactor(lastUsedMs: Long, nowMs: Long): Double {
            val ageDays = max(0.0, (nowMs - lastUsedMs).toDouble() / MILLIS_PER_DAY)
            return 1.0 + 1.8 / (1.0 + ageDays / 5.0)
        }

        fun editDistanceScore(a: String, b: String, costs: SpatialCostProvider? = null): Float {
            val m = a.length
            val n = b.length
            if (m == 0) return n.toFloat()
            if (n == 0) return m.toFloat()

            val dp = Array(m + 1) { FloatArray(n + 1) }
            for (i in 0..m) dp[i][0] = i * 0.88f
            for (j in 0..n) dp[0][j] = j * 0.85f

            for (i in 1..m) {
                val ca = a[i - 1]
                for (j in 1..n) {
                    val cb = b[j - 1]
                    val subCost = when {
                        ca == cb -> 0f
                        ca == '\'' || cb == '\'' -> 0.40f
                        else -> substitutionCost(ca, cb, costs)
                    }
                    val delCost = if (i >= 2 && a[i - 1] == a[i - 2]) 0.44f else 0.88f
                    val insCost = if ((j >= 2 && b[j - 1] == b[j - 2]) || cb == '\'') 0.44f else 0.85f

                    var best = dp[i - 1][j - 1] + subCost
                    val del = dp[i - 1][j] + delCost
                    if (del < best) best = del
                    val ins = dp[i][j - 1] + insCost
                    if (ins < best) best = ins

                    if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                        val trans = dp[i - 2][j - 2] + 0.35f
                        if (trans < best) best = trans
                    }
                    dp[i][j] = best
                }
            }
            return dp[m][n]
        }

        fun applyCasing(reference: String, target: String): String {
            if (target.isEmpty()) return target
            val lowerTarget = target.lowercase()
            val normalizedTarget = if (lowerTarget == "i" || lowerTarget.startsWith("i'")) {
                "I" + lowerTarget.substring(1)
            } else {
                target
            }
            if (reference.isEmpty()) return normalizedTarget
            val letters = reference.filter { it.isLetter() }
            if (letters.length >= 2 && letters.all { it.isUpperCase() }) {
                return normalizedTarget.uppercase()
            }
            if (reference[0].isUpperCase()) {
                return normalizedTarget.replaceFirstChar { it.uppercaseChar() }
            }
            return normalizedTarget
        }

        private fun formatKnownWordDisplay(
            rawInput: String,
            lower: String,
            explicitlyProtected: Boolean
        ): String {
            if (explicitlyProtected) return rawInput
            return when {
                lower == "i" -> "I"
                lower.startsWith("i'") -> "I" + lower.substring(1)
                else -> rawInput
            }
        }

        val CONTRACTION_SHORTCUTS: Map<String, String> = mapOf(
            "i" to "I",
            "im" to "I'm",
            "ive" to "I've",
            "dont" to "don't",
            "cant" to "can't",
            "wont" to "won't",
            "didnt" to "didn't",
            "doesnt" to "doesn't",
            "isnt" to "isn't",
            "arent" to "aren't",
            "wasnt" to "wasn't",
            "werent" to "weren't",
            "havent" to "haven't",
            "hasnt" to "hasn't",
            "hadnt" to "hadn't",
            "wouldnt" to "wouldn't",
            "couldnt" to "couldn't",
            "shouldnt" to "shouldn't",
            "thats" to "that's",
            "youre" to "you're",
            "theyre" to "they're",
            "theres" to "there's",
            "heres" to "here's",
            "whats" to "what's",
            "whos" to "who's",
            "wheres" to "where's",
            "hes" to "he's",
            "shes" to "she's",
            "youve" to "you've",
            "youll" to "you'll",
            "weve" to "we've",
            "theyve" to "they've",
            "theyll" to "they'll",
            "yall" to "y'all",
            "aint" to "ain't"
        )

        private val AMBIGUOUS_CONTRACTIONS: Map<String, String> = mapOf(
            "its" to "it's",
            "ill" to "I'll",
            "id" to "I'd",
            "well" to "we'll",
            "were" to "we're",
            "lets" to "let's",
            "hell" to "he'll",
            "shell" to "she'll",
            "wed" to "we'd"
        )

        private val STARTER_WORDS = listOf("I", "The", "Hi")
        private val FALLBACK_NEXT_WORDS = listOf("the", "to", "and")

        private val HINGLISH_BIGRAMS: Map<String, List<String>> = mapOf(
            "kya" to listOf("kar", "hua", "hai"),
            "kar" to listOf("raha", "rahe", "rahi"),
            "kr" to listOf("rha", "rhe", "rhi"),
            "raha" to listOf("hai", "hoon", "tha"),
            "rahe" to listOf("hain", "ho", "the"),
            "rahi" to listOf("hai", "hoon", "thi"),
            "nahi" to listOf("hai", "hoga", "pata"),
            "nhi" to listOf("hai", "hoga", "pta"),
            "haan" to listOf("bhai", "bilkul", "theek"),
            "bhai" to listOf("kya", "sun", "ek"),
            "yaar" to listOf("kya", "abhi", "bahut"),
            "theek" to listOf("hai", "se", "tha"),
            "thik" to listOf("hai", "se", "tha"),
            "achha" to listOf("hai", "laga", "theek"),
            "accha" to listOf("hai", "laga", "theek"),
            "bahut" to listOf("achha", "badhiya", "zyada"),
            "bohot" to listOf("achha", "badhiya", "zyada"),
            "abhi" to listOf("tak", "aata", "busy"),
            "kal" to listOf("milte", "subah", "shaam"),
            "aaj" to listOf("shaam", "raat", "subah"),
            "sab" to listOf("theek", "kuch", "log"),
            "kuch" to listOf("nahi", "bhi", "aur"),
            "koi" to listOf("baat", "nahi", "problem"),
            "baat" to listOf("hai", "kar", "nahi"),
            "pata" to listOf("nahi", "chala", "hai"),
            "pta" to listOf("nhi", "chala", "hai"),
            "mujhe" to listOf("nahi", "lagta", "pata"),
            "maine" to listOf("bola", "bheja", "dekha"),
            "chal" to listOf("raha", "theek", "bhai"),
            "chalo" to listOf("theek", "milte", "phir"),
            "bilkul" to listOf("sahi", "theek", "nahi"),
            "sahi" to listOf("hai", "bola", "baat"),
            "ghar" to listOf("pe", "aa", "ja"),
            "bhej" to listOf("de", "do", "diya"),
            "bol" to listOf("raha", "bhai", "na"),
            "dekh" to listOf("le", "lo", "raha"),
            "samajh" to listOf("gaya", "nahi", "aa")
        )

        private val COMMON_BIGRAMS: Map<String, List<String>> = mapOf(
            "i" to listOf("am", "have", "think", "got"),
            "i'm" to listOf("not", "going", "just", "sure"),
            "i'll" to listOf("be", "check", "send"),
            "i've" to listOf("been", "got", "had"),
            "you" to listOf("are", "can", "know"),
            "you're" to listOf("welcome", "right", "going"),
            "we" to listOf("can", "are", "have"),
            "they" to listOf("are", "have", "were"),
            "it" to listOf("is", "was", "will"),
            "it's" to listOf("a", "not", "been"),
            "that" to listOf("is", "was", "would"),
            "that's" to listOf("a", "great", "what"),
            "this" to listOf("is", "was", "will"),
            "how" to listOf("are", "is", "about"),
            "what" to listOf("is", "are", "do"),
            "where" to listOf("are", "is", "did"),
            "when" to listOf("are", "is", "you"),
            "why" to listOf("not", "is", "are"),
            "can" to listOf("you", "i", "we", "identify"),
            "could" to listOf("you", "be", "we", "identify"),
            "would" to listOf("be", "you", "like"),
            "will" to listOf("be", "do", "have", "identify"),
            "do" to listOf("you", "not", "it"),
            "did" to listOf("you", "not", "it"),
            "don't" to listOf("know", "think", "worry"),
            "didn't" to listOf("get", "know", "have"),
            "are" to listOf("you", "we", "they"),
            "is" to listOf("it", "the", "a"),
            "was" to listOf("a", "the", "just"),
            "have" to listOf("a", "to", "you"),
            "thank" to listOf("you", "so", "goodness"),
            "thanks" to listOf("for", "a", "so"),
            "good" to listOf("morning", "night", "idea"),
            "see" to listOf("you", "if", "what"),
            "let" to listOf("me", "us", "you"),
            "let's" to listOf("do", "go", "see"),
            "please" to listOf("let", "send", "check"),
            "sorry" to listOf("for", "about", "i"),
            "sounds" to listOf("good", "great", "like"),
            "looks" to listOf("good", "like", "great"),
            "on" to listOf("the", "my", "it"),
            "in" to listOf("the", "a", "my"),
            "at" to listOf("the", "home", "work"),
            "for" to listOf("the", "you", "a"),
            "to" to listOf("the", "be", "do", "identify"),
            "of" to listOf("the", "course", "this"),
            "with" to listOf("the", "you", "me"),
            "about" to listOf("the", "it", "to"),
            "going" to listOf("to", "on", "out"),
            "want" to listOf("to", "a", "you"),
            "need" to listOf("to", "a", "some"),
            "just" to listOf("a", "wanted", "got"),
            "no" to listOf("problem", "worries", "way"),
            "yes" to listOf("please", "i", "that"),
            "happy" to listOf("birthday", "to", "new"),
            "talk" to listOf("to", "soon", "later"),
            "call" to listOf("me", "you", "later"),
            "send" to listOf("me", "it", "you"),
            "check" to listOf("it", "out", "the"),
            "right" to listOf("now", "away", "here"),
            "make" to listOf("sure", "it", "a"),
            "be" to listOf("there", "right", "able"),
            "been" to listOf("a", "working", "good"),
            "get" to listOf("it", "the", "back"),
            "got" to listOf("it", "the", "a"),
            "know" to listOf("if", "what", "when"),
            "think" to listOf("it", "so", "we"),
            "working" to listOf("on", "with", "great"),
            "looking" to listOf("forward", "for", "at"),
            "forward" to listOf("to", "it", "the")
        )
    }
}
