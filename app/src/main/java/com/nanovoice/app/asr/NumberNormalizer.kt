package com.nanovoice.app.asr

/**
 * Pure-Kotlin, deterministic inverse text normalization (ITN) for spoken numbers.
 *
 * Converts ASR number words into digits while leaving ordinary English prose alone:
 * - Digit-by-digit sequences: `"nine three five one"` -> `"9351"`, `"two oh eight two"` -> `"2082"`,
 *   `"double nine eight one"` -> `"9981"`, `"triple zero"` -> `"000"`.
 * - Cardinals: `"twenty-five"` -> `"25"`, `"two hundred and fifty"` -> `"250"`,
 *   `"three thousand five hundred"` -> `"3500"`, `"five lakh"` -> `"5 lakh"`.
 * - Decimals, percentages, rupees and clock times: `"three point one four"` -> `"3.14"`,
 *   `"ten point five percent"` -> `"10.5%"`, `"rupees five hundred"` -> `"₹500"`,
 *   `"five thirty pm"` -> `"5:30 pm"`.
 *
 * Prose safeguards: a lone single digit word (`"one"`..`"nine"`, `"zero"`) converts only when a
 * unit, quantifier, plural noun, or number context (`"page"`, `"step"`, ...) sits next to it, and
 * `"one"` is stricter still (`"the one ending with"`, `"one more thing"`, `"no one"` stay as-is).
 * `"oh"` is only a zero inside a digit sequence. Text between tokens of a number must be plain
 * whitespace or a single hyphen, so punctuation always splits numbers and is preserved.
 *
 * Text with no number words is returned as the same instance.
 */
object NumberNormalizer {

    private val DIGITS = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9
    )
    private val TEENS = mapOf(
        "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19
    )
    private val TENS = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90
    )
    private val SCALES = mapOf(
        "thousand" to 1_000L, "million" to 1_000_000L, "billion" to 1_000_000_000L
    )
    private const val HUNDRED = "hundred"

    private val RUPEE_WORDS = setOf("rupees", "rupee")

    /** Words after a lone digit 2..9 / 0 that make it numeric. */
    private val UNIT_WORDS = setOf(
        "second", "seconds", "sec", "secs", "minute", "minutes", "min", "mins",
        "hour", "hours", "hr", "hrs", "day", "days", "week", "weeks", "month", "months",
        "year", "years", "yr", "yrs", "am", "pm", "o'clock", "o\u2019clock",
        "item", "items", "piece", "pieces", "people", "person", "persons", "times",
        "kg", "kgs", "kilo", "kilos", "kilogram", "kilograms", "gram", "grams",
        "km", "kms", "kilometer", "kilometers", "kilometre", "kilometres",
        "meter", "meters", "metre", "metres", "mile", "miles", "cm", "mm",
        "inch", "inches", "foot", "feet", "litre", "litres", "liter", "liters", "ml",
        "gb", "mb", "tb", "kb", "dollar", "dollars", "euro", "euros",
        "lakh", "lakhs", "lac", "lacs", "crore", "crores"
    )

    /** Strict unit set for a lone "one" so idioms like "one day", "one more" stay untouched. */
    private val ONE_UNIT_WORDS = setOf(
        "am", "pm", "o'clock", "o\u2019clock", "kg", "km", "cm", "mm", "ml",
        "gb", "mb", "tb", "kb", "lakh", "lac", "crore"
    )

    /** Words before a lone digit that make it numeric ("page three", "step one"). */
    private val NUMBER_PRECEDERS = setOf(
        "number", "page", "step", "chapter", "level", "version", "room", "floor", "gate",
        "platform", "option", "section", "episode", "season", "volume", "track", "seat",
        "grade", "phase", "round", "slide", "figure", "row", "column"
    )

    /** Words ending in "s" that are not plural nouns, so "two is" or "three plus" stay prose. */
    private val NON_PLURAL_S = setOf(
        "is", "was", "has", "does", "goes", "this", "thus", "its", "his", "hers", "ours",
        "yours", "theirs", "us", "as", "yes", "plus", "minus", "less", "unless", "across",
        "versus", "perhaps", "always", "besides", "whereas", "towards", "afterwards",
        "nevertheless", "regardless", "chess", "gross", "ones", "process", "access"
    )

    private const val NONE = 0
    private const val UNIT = 1
    private const val TEEN = 2
    private const val TENS_KIND = 3
    private const val HUNDRED_KIND = 4
    private const val SCALE_KIND = 5
    private const val AND_KIND = 6
    private const val ZERO_KIND = 7

    private class Tokens(val text: String) {
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        val words = ArrayList<String>()
        val size get() = words.size

        /** True when token [a] and the following token [a]+1 are separated only by whitespace or one hyphen. */
        fun joined(a: Int): Boolean {
            val b = a + 1
            if (a < 0 || b >= size) return false
            val from = ends[a]
            val to = starts[b]
            if (to <= from) return false
            if (to - from == 1 && text[from] == '-') return true
            for (k in from until to) {
                if (!text[k].isWhitespace()) return false
            }
            return true
        }

        fun word(i: Int): String? = if (i in 0 until size) words[i] else null
    }

    private class NumParse(val endTok: Int, val digits: String, val weak: Boolean, val value: Long)

    fun normalize(text: String): String {
        if (text.isEmpty()) return text
        val tokens = tokenize(text) ?: return text

        var out: StringBuilder? = null
        var copied = 0
        var i = 0
        while (i < tokens.size) {
            val match = matchAt(tokens, i)
            if (match == null) {
                i++
                continue
            }
            val (endTok, replacement) = match
            val sb = out ?: StringBuilder(text.length).also { out = it }
            sb.append(text, copied, tokens.starts[i])
            sb.append(replacement)
            copied = tokens.ends[endTok - 1]
            i = endTok
        }
        val sb = out ?: return text
        sb.append(text, copied, text.length)
        return sb.toString()
    }

    /** Splits [text] into letter/apostrophe words. Returns null when no number word is present. */
    private fun tokenize(text: String): Tokens? {
        val tokens = Tokens(text)
        var hasTrigger = false
        var k = 0
        val n = text.length
        while (k < n) {
            if (!text[k].isLetter()) {
                k++
                continue
            }
            val start = k
            while (k < n && (text[k].isLetter() || isInnerApostrophe(text, k))) k++
            val word = text.substring(start, k).lowercase()
            tokens.starts.add(start)
            tokens.ends.add(k)
            tokens.words.add(word)
            if (!hasTrigger && isTrigger(word)) hasTrigger = true
        }
        return if (hasTrigger) tokens else null
    }

    private fun isInnerApostrophe(text: String, k: Int): Boolean {
        val c = text[k]
        if (c != '\'' && c != '\u2019') return false
        return k > 0 && text[k - 1].isLetter() && k + 1 < text.length && text[k + 1].isLetter()
    }

    private fun isTrigger(word: String): Boolean =
        word in DIGITS || word in TEENS || word in TENS || word == HUNDRED || word in SCALES

    private fun isNonZeroDigit(word: String?): Boolean {
        val d = DIGITS[word ?: return false] ?: return false
        return d != 0
    }

    /** Returns (exclusive end token, replacement) for a number starting at token [i], or null. */
    private fun matchAt(t: Tokens, i: Int): Pair<Int, String>? {
        val w = t.words[i]

        // "rupees five hundred" -> "₹500"
        if (w in RUPEE_WORDS && t.joined(i)) {
            val num = parseNumber(t, i + 1) ?: return null
            val withDecimal = parseDecimal(t, num)
            return withDecimal.endTok to "\u20B9" + withDecimal.digits
        }

        parseTime(t, i)?.let { return it }

        val num = parseNumber(t, i) ?: return null
        val decimal = parseDecimal(t, num)
        var end = decimal.endTok
        var strong = !decimal.weak

        val next = if (t.joined(end - 1)) t.word(end) else null
        if (next == "percent" || (next == "per" && t.joined(end) && t.word(end + 1) == "cent")) {
            val stop = if (next == "percent") end + 1 else end + 2
            return stop to decimal.digits + "%"
        }
        if (next != null && next in RUPEE_WORDS) {
            return (end + 1) to "\u20B9" + decimal.digits
        }

        if (!strong) strong = weakHasContext(t, i, end, decimal)
        if (!strong) return null
        return end to decimal.digits
    }

    private fun weakHasContext(t: Tokens, start: Int, end: Int, num: NumParse): Boolean {
        // Bare "hundred"/"thousand" only convert with percent/currency (handled by caller).
        if (t.words[start] == HUNDRED || t.words[start] in SCALES) return false
        val isOne = num.value == 1L
        val next = if (t.joined(end - 1)) t.word(end) else null
        val prev = if (t.joined(start - 1)) t.word(start - 1) else null

        if (prev != null && prev in NUMBER_PRECEDERS) return true
        if (next == null) return false
        if (isOne) return next in ONE_UNIT_WORDS
        if (next in UNIT_WORDS) return true
        // Adjacent to another number word: "five thirty" -> "5 30" instead of "five 30".
        if (next in DIGITS || next in TEENS || next in TENS) return true
        // Plural noun after a small count: "three dogs", "two tickets".
        return num.value != 0L && next.length >= 3 && next.endsWith('s') &&
            !next.endsWith("'s") && !next.endsWith("\u2019s") && next !in NON_PLURAL_S
    }

    /** Digit-by-digit sequence (2+ digits) first, then a cardinal number. */
    private fun parseNumber(t: Tokens, i: Int): NumParse? =
        parseDigitSequence(t, i) ?: parseCardinal(t, i)

    private fun parseDigitSequence(t: Tokens, i: Int): NumParse? {
        val sb = StringBuilder()
        var j = i
        while (j < t.size && (j == i || t.joined(j - 1))) {
            val w = t.words[j]
            val d = DIGITS[w]
            if (d != null) {
                sb.append(('0' + d))
                j++
                continue
            }
            if ((w == "double" || w == "triple") && t.joined(j)) {
                val nextWord = t.words[j + 1]
                val nd = DIGITS[nextWord] ?: if (nextWord == "oh") 0 else null
                if (nd != null) {
                    repeat(if (w == "double") 2 else 3) { sb.append(('0' + nd)) }
                    j += 2
                    continue
                }
            }
            if (w == "oh" && sb.isNotEmpty() && ohLeadsToDigit(t, j)) {
                sb.append('0')
                j++
                continue
            }
            break
        }
        if (sb.length < 2) return null
        return NumParse(endTok = j, digits = sb.toString(), weak = false, value = -1L)
    }

    /** "oh" is a zero only when more digits follow it ("two oh eight", "nine oh oh one"). */
    private fun ohLeadsToDigit(t: Tokens, j: Int): Boolean {
        var k = j
        while (t.joined(k) && t.words[k + 1] == "oh") k++
        if (!t.joined(k)) return false
        val w = t.words[k + 1]
        return w in DIGITS || w == "double" || w == "triple"
    }

    private fun parseCardinal(t: Tokens, i: Int): NumParse? {
        var total = 0L
        var current = 0L
        var last = NONE
        var lastScale = Long.MAX_VALUE
        var hundredInCurrent = false
        var consumed = 0
        var bare = false
        var j = i
        var end = i

        loop@ while (j < t.size) {
            if (j > i && !t.joined(j - 1)) break
            val w = t.words[j]
            val digit = DIGITS[w]
            val teen = TEENS[w]
            val tens = TENS[w]
            val scale = SCALES[w]
            when {
                digit == 0 -> {
                    if (last != NONE) break@loop
                    last = ZERO_KIND
                    j++; end = j; consumed++
                    break@loop
                }
                digit != null -> {
                    if (last == UNIT || last == TEEN || last == ZERO_KIND) break@loop
                    current += digit
                    last = UNIT
                }
                teen != null -> {
                    if (last != NONE && last != HUNDRED_KIND && last != SCALE_KIND && last != AND_KIND) break@loop
                    current += teen
                    last = TEEN
                }
                tens != null -> {
                    if (last != NONE && last != HUNDRED_KIND && last != SCALE_KIND && last != AND_KIND) break@loop
                    current += tens
                    last = TENS_KIND
                }
                w == HUNDRED -> {
                    if (last == NONE) {
                        current = 100
                        bare = true
                    } else if ((last == UNIT || last == TEEN || last == TENS_KIND) &&
                        !hundredInCurrent && current in 1..99
                    ) {
                        current *= 100
                    } else {
                        break@loop
                    }
                    hundredInCurrent = true
                    last = HUNDRED_KIND
                }
                scale != null -> {
                    if (scale >= lastScale) break@loop
                    if (last == NONE) {
                        total = scale
                        bare = true
                    } else if (last != AND_KIND && last != SCALE_KIND && current > 0) {
                        total += current * scale
                        current = 0
                    } else {
                        break@loop
                    }
                    hundredInCurrent = false
                    lastScale = scale
                    last = SCALE_KIND
                }
                w == "and" -> {
                    if (last != HUNDRED_KIND && last != SCALE_KIND) break@loop
                    val nextWord = if (t.joined(j)) t.words[j + 1] else null
                    if (!isNonZeroDigit(nextWord) && nextWord !in TEENS && nextWord !in TENS) break@loop
                    last = AND_KIND
                    j++
                    continue@loop
                }
                else -> break@loop
            }
            j++
            end = j
            consumed++
        }

        if (consumed == 0) return null
        val value = total + current
        val weak = bare || (consumed == 1 && value <= 9)
        return NumParse(endTok = end, digits = value.toString(), weak = weak, value = value)
    }

    /** Appends a spoken decimal part: "three point one four" -> "3.14". */
    private fun parseDecimal(t: Tokens, num: NumParse): NumParse {
        val p = num.endTok
        if (!t.joined(p - 1) || t.word(p) != "point" || !t.joined(p)) return num
        val sb = StringBuilder(num.digits).append('.')
        var j = p + 1
        var fracCount = 0
        while (j < t.size && (j == p + 1 || t.joined(j - 1))) {
            val w = t.words[j]
            val d = DIGITS[w] ?: if (w == "oh") 0 else null
            if (d == null) break
            sb.append(('0' + d))
            fracCount++
            j++
        }
        if (fracCount == 0) return num
        return NumParse(endTok = j, digits = sb.toString(), weak = false, value = num.value)
    }

    /** "five thirty pm" -> "5:30 pm", "ten oh five am" -> "10:05 am" (am/pm left in place). */
    private fun parseTime(t: Tokens, i: Int): Pair<Int, String>? {
        val hw = t.words[i]
        val hour = DIGITS[hw] ?: TEENS[hw]?.takeIf { it <= 12 } ?: return null
        if (hour == 0 || !t.joined(i)) return null
        var j = i + 1
        val mw = t.words[j]
        val minutes: Int
        if (mw == "oh" && t.joined(j) && isNonZeroDigit(t.words[j + 1])) {
            minutes = DIGITS.getValue(t.words[j + 1])
            j += 2
        } else if (TEENS[mw] != null) {
            minutes = TEENS.getValue(mw)
            j += 1
        } else if (TENS[mw] != null && TENS.getValue(mw) <= 50) {
            var m = TENS.getValue(mw)
            j += 1
            if (t.joined(j - 1) && isNonZeroDigit(t.word(j))) {
                m += DIGITS.getValue(t.words[j])
                j += 1
            }
            minutes = m
        } else {
            return null
        }
        if (!t.joined(j - 1)) return null
        val suffix = t.word(j)
        if (suffix != "am" && suffix != "pm") return null
        return j to "$hour:" + minutes.toString().padStart(2, '0')
    }
}
