package com.nanovoice.app.keyboard.touch

import com.nanovoice.app.keyboard.swipe.QwertyGeometry
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max

/**
 * Personal substitution-cost hook for autocorrect's spatial edit distance.
 * [typed] is the key the touch landed on, [intended] is the candidate word's letter.
 */
fun interface SpatialCostProvider {
    fun substitutionCost(typed: Char, intended: Char, baseCost: Float): Float
}

/**
 * Adaptive per-key touch hitbox calibration plus personal key-confusion costs.
 *
 * Offsets are stored per letter in key units (`dx`: fraction of key width, + = right;
 * `dy`: fraction of key height, + = down). They describe where this user's touches for a key
 * actually land relative to the drawn key center, already scaled by [APPLY_GAIN]. Hit testing
 * shifts every letter key's touch cell by its offset, so a key whose touches drift down-left
 * (the right-thumb keys `o, p, i, u, l, k`) captures those taps instead of its neighbor.
 *
 * Seeds come from the user's own training export (see `tools/analyze_touch_offsets.py`):
 * 6,477 typing events with tap points, per-key means with n >= 20, scaled by 0.6 and clamped.
 * 0.6 was the best gain in a held-out replay (summed over 5 random half splits: 213 mistaps
 * fixed vs 155 clean taps flipped; gain 1.0 broke more than it fixed).
 *
 * Online learning: every cleanly committed word nudges the offsets of its keys with an EMA,
 * and every self-correction (`X<BS>Y`) or single-letter autocorrection adds a confusion count
 * and an observation for the intended key. Offsets are always clamped to ±[MAX_OFFSET].
 *
 * Thread-safety: mutations are synchronized; hot-path readers see plain float reads.
 */
class AdaptiveTouchCalibrator(
    private val seedOffsets: Map<Char, KeyOffset> = SEED_OFFSETS,
    private val seedConfusions: Map<String, Int> = SEED_CONFUSIONS,
    private val emaAlpha: Float = DEFAULT_EMA_ALPHA,
    private val discountPerLogCount: Float = DEFAULT_DISCOUNT_PER_LOG_COUNT
) : SpatialCostProvider {

    data class KeyOffset(val dx: Float, val dy: Float)

    @Volatile
    var enabled: Boolean = true

    private val lock = Any()
    private val offX = FloatArray(26)
    private val offY = FloatArray(26)
    private val confusions = IntArray(26 * 26)

    @Volatile
    private var costTable: FloatArray = FloatArray(26 * 26) { Float.NaN }

    /** Increments on every learned change; callers persist when it moves. */
    @Volatile
    var version: Long = 0L
        private set

    // Slot pitch / key size, used to express a mistap relative to the intended key.
    @Volatile
    private var slotOverKeyW: Float = DEFAULT_SLOT_OVER_KEY_W

    @Volatile
    private var pitchOverKeyH: Float = DEFAULT_PITCH_OVER_KEY_H

    init {
        resetToSeed()
    }

    fun offsetOf(ch: Char): KeyOffset {
        val i = ch.lowercaseChar() - 'a'
        if (i !in 0..25) return KeyOffset(0f, 0f)
        return KeyOffset(offX[i], offY[i])
    }

    fun confusionCount(typed: Char, intended: Char): Int {
        val a = typed.lowercaseChar() - 'a'
        val b = intended.lowercaseChar() - 'a'
        if (a !in 0..25 || b !in 0..25) return 0
        return confusions[a * 26 + b]
    }

    fun updateLayoutRatios(slotOverKeyWidth: Float, pitchOverKeyHeight: Float) {
        if (slotOverKeyWidth in 1f..2f) slotOverKeyW = slotOverKeyWidth
        if (pitchOverKeyHeight in 1f..2f) pitchOverKeyH = pitchOverKeyHeight
    }

    /**
     * Picks the letter cell for a touch at ([x], [y]) px. Each cell is the key's slot
     * (key + half gap on each side, [halfSlotW] x [halfPitchH]) shifted by the key's offset.
     * The best cell minimizes the normalized Chebyshev distance, which with zero offsets is
     * exactly the plain slot grid. Returns an index into [chars], or -1 if [chars] is empty.
     */
    fun resolveLetterCell(
        x: Float,
        y: Float,
        chars: CharArray,
        centerX: FloatArray,
        centerY: FloatArray,
        keyW: Float,
        keyH: Float,
        halfSlotW: Float,
        halfPitchH: Float
    ): Int {
        if (chars.isEmpty() || halfSlotW <= 0f || halfPitchH <= 0f) return -1
        val useOffsets = enabled
        var best = -1
        var bestScore = Float.POSITIVE_INFINITY
        for (k in chars.indices) {
            val i = chars[k] - 'a'
            val ox = if (useOffsets && i in 0..25) offX[i] * keyW else 0f
            val oy = if (useOffsets && i in 0..25) offY[i] * keyH else 0f
            val sx = abs(x - (centerX[k] + ox)) / halfSlotW
            val sy = abs(y - (centerY[k] + oy)) / halfPitchH
            val score = if (sx > sy) sx else sy
            if (score < bestScore) {
                bestScore = score
                best = k
            }
        }
        return best
    }

    /** A touch for [ch] that landed at ([dx], [dy]) key units from the drawn center of [ch]. */
    fun observeTap(ch: Char, dx: Float, dy: Float) {
        val i = ch.lowercaseChar() - 'a'
        if (i !in 0..25 || dx.isNaN() || dy.isNaN()) return
        if (abs(dx) > MAX_OBSERVATION || abs(dy) > MAX_OBSERVATION) return
        synchronized(lock) {
            offX[i] = clampOffset(offX[i] + emaAlpha * (APPLY_GAIN * dx - offX[i]))
            offY[i] = clampOffset(offY[i] + emaAlpha * (APPLY_GAIN * dy - offY[i]))
            version++
        }
    }

    /**
     * A touch landed on [typed] at ([dx], [dy]) relative to [typed]'s center but the user meant
     * [intended]. Records the confusion and feeds the intended key's offset estimate.
     */
    fun observeSubstitution(typed: Char, intended: Char, dx: Float = Float.NaN, dy: Float = Float.NaN) {
        val a = typed.lowercaseChar() - 'a'
        val b = intended.lowercaseChar() - 'a'
        if (a !in 0..25 || b !in 0..25 || a == b) return
        if (QwertyGeometry.distance(typed, intended) > MAX_CONFUSION_DISTANCE) return
        synchronized(lock) {
            val idx = a * 26 + b
            confusions[idx] = (confusions[idx] + 1).coerceAtMost(MAX_CONFUSION_COUNT)
            rebuildCostTableLocked()
            version++
        }
        if (!dx.isNaN() && !dy.isNaN()) {
            val ca = QwertyGeometry.coordOf(typed) ?: return
            val cb = QwertyGeometry.coordOf(intended) ?: return
            val rel = (ca.x - cb.x) * slotOverKeyW
            val relY = ((ca.y - cb.y) / QwertyGeometry.ROW_STEP) * pitchOverKeyH
            observeTap(intended, dx + rel, dy + relY)
        }
    }

    override fun substitutionCost(typed: Char, intended: Char, baseCost: Float): Float {
        if (!enabled) return baseCost
        val a = typed.lowercaseChar() - 'a'
        val b = intended.lowercaseChar() - 'a'
        if (a !in 0..25 || b !in 0..25) return baseCost
        val v = costTable[a * 26 + b]
        return if (v.isNaN()) baseCost else minOf(v, baseCost)
    }

    fun resetToSeed() {
        synchronized(lock) {
            offX.fill(0f)
            offY.fill(0f)
            confusions.fill(0)
            for ((c, o) in seedOffsets) {
                val i = c - 'a'
                if (i in 0..25) {
                    offX[i] = clampOffset(o.dx)
                    offY[i] = clampOffset(o.dy)
                }
            }
            for ((pair, n) in seedConfusions) {
                if (pair.length != 2) continue
                val a = pair[0] - 'a'
                val b = pair[1] - 'a'
                if (a in 0..25 && b in 0..25 && a != b &&
                    QwertyGeometry.distance(pair[0], pair[1]) <= MAX_CONFUSION_DISTANCE
                ) {
                    confusions[a * 26 + b] = n.coerceIn(0, MAX_CONFUSION_COUNT)
                }
            }
            rebuildCostTableLocked()
            version++
        }
    }

    /** Compact text form for SharedPreferences: `v1|dx,dy;... (26)|ab:n,cd:n`. */
    fun serialize(): String = synchronized(lock) {
        val sb = StringBuilder(512).append("v1|")
        for (i in 0 until 26) {
            if (i > 0) sb.append(';')
            sb.append(round4(offX[i])).append(',').append(round4(offY[i]))
        }
        sb.append('|')
        var first = true
        for (a in 0 until 26) for (b in 0 until 26) {
            val n = confusions[a * 26 + b]
            if (n <= 0) continue
            if (!first) sb.append(',')
            first = false
            sb.append('a' + a).append('a' + b).append(':').append(n)
        }
        sb.toString()
    }

    /** Restores state written by [serialize]. Returns false (state unchanged) on malformed input. */
    fun restore(serialized: String?): Boolean {
        if (serialized.isNullOrEmpty()) return false
        val parts = serialized.split('|')
        if (parts.size != 3 || parts[0] != "v1") return false
        val keys = parts[1].split(';')
        if (keys.size != 26) return false
        val nx = FloatArray(26)
        val ny = FloatArray(26)
        for (i in 0 until 26) {
            val xy = keys[i].split(',')
            if (xy.size != 2) return false
            nx[i] = xy[0].toFloatOrNull()?.takeIf { !it.isNaN() } ?: return false
            ny[i] = xy[1].toFloatOrNull()?.takeIf { !it.isNaN() } ?: return false
        }
        val conf = IntArray(26 * 26)
        if (parts[2].isNotEmpty()) {
            for (entry in parts[2].split(',')) {
                val colon = entry.indexOf(':')
                if (colon != 2) return false
                val a = entry[0] - 'a'
                val b = entry[1] - 'a'
                val n = entry.substring(3).toIntOrNull() ?: return false
                if (a !in 0..25 || b !in 0..25) return false
                conf[a * 26 + b] = n.coerceIn(0, MAX_CONFUSION_COUNT)
            }
        }
        synchronized(lock) {
            for (i in 0 until 26) {
                offX[i] = clampOffset(nx[i])
                offY[i] = clampOffset(ny[i])
            }
            conf.copyInto(confusions)
            rebuildCostTableLocked()
            version++
        }
        return true
    }

    private fun rebuildCostTableLocked() {
        val table = FloatArray(26 * 26) { Float.NaN }
        for (a in 0 until 26) for (b in 0 until 26) {
            val n = confusions[a * 26 + b]
            if (n < MIN_CONFUSIONS_FOR_DISCOUNT) continue
            val ca = 'a' + a
            val cb = 'a' + b
            val base = QwertyGeometry.substitutionCost(ca, cb)
            table[a * 26 + b] = base * discountFactor(n, discountPerLogCount)
        }
        costTable = table
    }

    /**
     * Per-word tap buffer feeding the calibrator from IME keystrokes. Not thread-safe; use from
     * the IME main thread only.
     *
     * Call [startWord] when a new word begins, [onLetterTap] per letter key, [markUntracked] for
     * characters without tap metrics, [onBackspace] per end-of-word backspace, then
     * [onWordCommitted]. A single-letter autocorrection is only learned once the next word starts,
     * so an immediate Backspace revert ([onAutocorrectReverted]) can drop it.
     */
    class WordTapBuffer(private val calibrator: AdaptiveTouchCalibrator) {
        private class Tap(val ch: Char, val dx: Float, val dy: Float)
        private class PendingSub(val typed: Char, val intended: Char, val dx: Float, val dy: Float)

        private val taps = ArrayList<Tap>(24)
        private var backspaced: Tap? = null
        private var backspacesInRow = 0
        private var dirty = false
        private var pendingAutocorrect: PendingSub? = null

        val tapCount: Int get() = taps.size

        fun startWord() {
            flushPendingAutocorrect()
            clear()
        }

        fun onLetterTap(ch: Char, dx: Float, dy: Float) {
            val lower = ch.lowercaseChar()
            if (lower !in 'a'..'z') {
                markUntracked()
                return
            }
            val prev = backspaced
            if (prev != null && backspacesInRow == 1 && prev.ch != lower) {
                // "X<BS>Y": the touch on X was meant for Y.
                calibrator.observeSubstitution(prev.ch, lower, prev.dx, prev.dy)
            }
            backspaced = null
            backspacesInRow = 0
            taps.add(Tap(lower, dx, dy))
        }

        fun markUntracked() {
            backspaced = null
            backspacesInRow = 0
            dirty = true
        }

        fun onBackspace() {
            backspacesInRow++
            if (taps.isNotEmpty()) {
                val removed = taps.removeAt(taps.lastIndex)
                backspaced = if (backspacesInRow == 1) removed else null
            } else {
                backspaced = null
            }
            dirty = true
        }

        /**
         * [rawTyped] is what the taps spelled, [committed] what ended up in the editor.
         * Clean words (no backspace, committed == typed) feed every tap; a same-length
         * single-letter autocorrection queues that substitution and feeds the other taps.
         */
        fun onWordCommitted(rawTyped: String, committed: String) {
            try {
                val raw = rawTyped.lowercase()
                val fin = committed.lowercase()
                if (taps.size != raw.length || raw.isEmpty()) return
                for (k in taps.indices) if (taps[k].ch != raw[k]) return
                if (raw == fin) {
                    if (!dirty) for (t in taps) calibrator.observeTap(t.ch, t.dx, t.dy)
                    return
                }
                if (raw.length != fin.length) return
                var diffAt = -1
                for (k in raw.indices) {
                    if (raw[k] != fin[k]) {
                        if (diffAt >= 0) return
                        diffAt = k
                    }
                }
                if (diffAt < 0 || fin[diffAt] !in 'a'..'z') return
                val t = taps[diffAt]
                pendingAutocorrect = PendingSub(t.ch, fin[diffAt], t.dx, t.dy)
            } finally {
                clear()
            }
        }

        fun onAutocorrectReverted() {
            pendingAutocorrect = null
        }

        fun flushPendingAutocorrect() {
            val p = pendingAutocorrect ?: return
            pendingAutocorrect = null
            calibrator.observeSubstitution(p.typed, p.intended, p.dx, p.dy)
        }

        fun clear() {
            taps.clear()
            backspaced = null
            backspacesInRow = 0
            dirty = false
        }
    }

    companion object {
        /** Fraction of the measured mean shift that is applied (held-out replay optimum). */
        const val APPLY_GAIN = 0.6f

        /** Hard bound on any applied offset, in key widths / heights. */
        const val MAX_OFFSET = 0.35f
        const val DEFAULT_EMA_ALPHA = 0.01f
        private const val MAX_OBSERVATION = 1.6f
        private const val MAX_CONFUSION_DISTANCE = 1.55f
        private const val MAX_CONFUSION_COUNT = 500
        const val MIN_CONFUSIONS_FOR_DISCOUNT = 3
        const val DEFAULT_DISCOUNT_PER_LOG_COUNT = 0.03f
        private const val MIN_DISCOUNT_FACTOR = 0.80f
        const val DEFAULT_SLOT_OVER_KEY_W = 1.126f
        const val DEFAULT_PITCH_OVER_KEY_H = 1.166f

        /** Cost multiplier for a typed->intended pair seen [n] times (never below [MIN_DISCOUNT_FACTOR]). */
        fun discountFactor(n: Int, perLogCount: Float = DEFAULT_DISCOUNT_PER_LOG_COUNT): Float =
            max(MIN_DISCOUNT_FACTOR, 1f - perLogCount * ln(1f + n.toFloat()))

        private fun clampOffset(v: Float): Float = v.coerceIn(-MAX_OFFSET, MAX_OFFSET)

        private fun round4(v: Float): Float = kotlin.math.round(v * 10_000f) / 10_000f

        /**
         * Applied offsets (0.6 x measured mean, key units) from Ayush's export,
         * keys with n >= 20 only. `q` (n=8) stays at zero. Note the right-thumb keys:
         * `o` and `p` drift left, `u`/`i`/`o` drift down, `m`/`n` drift up.
         */
        val SEED_OFFSETS: Map<Char, KeyOffset> = mapOf(
            'w' to KeyOffset(0.104f, 0.061f), // n=441
            'e' to KeyOffset(0.033f, 0.065f), // n=1917
            'r' to KeyOffset(0.020f, 0.063f), // n=805
            't' to KeyOffset(0.020f, 0.059f), // n=1556
            'y' to KeyOffset(-0.008f, 0.069f), // n=489
            'u' to KeyOffset(0.038f, 0.120f), // n=552
            'i' to KeyOffset(0.000f, 0.093f), // n=1366
            'o' to KeyOffset(-0.080f, 0.092f), // n=1455
            'p' to KeyOffset(-0.128f, 0.044f), // n=284
            'a' to KeyOffset(-0.010f, -0.011f), // n=1536
            's' to KeyOffset(0.051f, 0.024f), // n=1045
            'd' to KeyOffset(0.006f, 0.034f), // n=673
            'f' to KeyOffset(-0.022f, 0.043f), // n=302
            'g' to KeyOffset(-0.034f, 0.032f), // n=426
            'h' to KeyOffset(-0.034f, 0.025f), // n=974
            'j' to KeyOffset(0.006f, 0.041f), // n=40
            'k' to KeyOffset(0.061f, -0.009f), // n=309
            'l' to KeyOffset(-0.028f, -0.017f), // n=726
            'z' to KeyOffset(0.004f, 0.040f), // n=25
            'x' to KeyOffset(-0.017f, -0.032f), // n=29
            'c' to KeyOffset(-0.008f, 0.009f), // n=411
            'v' to KeyOffset(-0.044f, -0.012f), // n=152
            'b' to KeyOffset(-0.064f, -0.038f), // n=300
            'n' to KeyOffset(0.028f, -0.051f), // n=1206
            'm' to KeyOffset(-0.017f, -0.078f) // n=425
        )

        /**
         * Typed->intended adjacent-key substitutions mined from the export (autocorrections
         * and `X<BS>Y` self-corrections), count >= 3. Key = typed + intended.
         */
        val SEED_CONFUSIONS: Map<String, Int> = mapOf(
            "io" to 50, "ko" to 34, "re" to 23, "ew" to 19, "kl" to 18, "op" to 18,
            "ds" to 17, "ji" to 16, "ui" to 14, "po" to 12, "iu" to 11, "oi" to 11,
            "yt" to 11, "sa" to 11, "lo" to 11, "rt" to 11, "mn" to 11, "km" to 10,
            "jn" to 9, "we" to 9, "tr" to 9, "gh" to 8, "ju" to 8, "as" to 6,
            "bn" to 6, "es" to 6, "fd" to 6, "de" to 6, "vb" to 6, "cf" to 5,
            "yu" to 5, "nm" to 5, "ws" to 4, "ol" to 4, "ki" to 4, "fg" to 3,
            "dr" to 3, "xz" to 3, "ft" to 3, "hg" to 3, "df" to 3, "uy" to 3,
            "gt" to 3, "hu" to 3, "pl" to 3, "ty" to 3, "er" to 3
        )
    }
}
