package com.nanovoice.app.keyboard.swipe

import kotlin.math.hypot

/**
 * Shared normalized QWERTY coordinate geometry matching SwiftKey's exact key layout.
 *
 * Units are normalized key-widths:
 * - Row 0 (q..p): x in 0.5..9.5, y = 0.0
 * - Row 1 (a..l): x in 1.0..9.0, y = ROW_STEP (1.25)
 * - Row 2 (z..m): x in 2.0..8.0, y = 2 * ROW_STEP (2.50)
 *
 * Both the live keyboard view and JVM unit tests use this exact coordinate frame.
 */
object QwertyGeometry {
    const val ROW_STEP = 1.25f

    data class KeyCoord(val ch: Char, val x: Float, val y: Float)

    private val row0 = "qwertyuiop"
    private val row1 = "asdfghjkl"
    private val row2 = "zxcvbnm"

    private val coordsByChar: Array<KeyCoord?> = Array(26) { null }
    val allLetterCoords: List<KeyCoord>

    /** Pairwise Euclidean distances between every pair of lowercase letters 'a'..'z'. */
    private val distTable: Array<FloatArray> = Array(26) { FloatArray(26) }

    /** Adjacent keys (distance <= 1.55 key widths) for QWERTY-aware autocorrect and swipe pruning. */
    private val nearbyKeys: Array<CharArray> = Array(26) { CharArray(0) }

    init {
        val list = ArrayList<KeyCoord>(26)
        for (i in row0.indices) {
            val c = row0[i]
            val kc = KeyCoord(c, i + 0.5f, 0f)
            coordsByChar[c - 'a'] = kc
            list.add(kc)
        }
        for (i in row1.indices) {
            val c = row1[i]
            val kc = KeyCoord(c, i + 1.0f, ROW_STEP)
            coordsByChar[c - 'a'] = kc
            list.add(kc)
        }
        for (i in row2.indices) {
            val c = row2[i]
            val kc = KeyCoord(c, i + 2.0f, 2f * ROW_STEP)
            coordsByChar[c - 'a'] = kc
            list.add(kc)
        }
        allLetterCoords = list

        for (i in 0 until 26) {
            val a = coordsByChar[i]!!
            val near = ArrayList<Char>()
            for (j in 0 until 26) {
                val b = coordsByChar[j]!!
                val d = hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()
                distTable[i][j] = d
                if (i != j && d <= 1.55f) {
                    near.add(('a'.code + j).toChar())
                }
            }
            nearbyKeys[i] = near.toCharArray()
        }
    }

    fun coordOf(ch: Char): KeyCoord? {
        val lower = ch.lowercaseChar()
        val idx = lower - 'a'
        return if (idx in 0..25) coordsByChar[idx] else null
    }

    fun distance(a: Char, b: Char): Float {
        val ia = a.lowercaseChar() - 'a'
        val ib = b.lowercaseChar() - 'a'
        if (ia !in 0..25 || ib !in 0..25) return 3.0f
        return distTable[ia][ib]
    }

    /**
     * Keyboard-proximity substitution cost for autocorrect Damerau-Levenshtein:
     * adjacent keys cost 0.52, near keys cost 0.85, distant keys cost 1.15.
     */
    fun substitutionCost(a: Char, b: Char): Float {
        if (a == b) return 0f
        val d = distance(a, b)
        return when {
            d <= 1.38f -> 0.52f
            d <= 1.85f -> 0.85f
            else -> 1.15f
        }
    }

    fun neighborsOf(ch: Char): CharArray {
        val idx = ch.lowercaseChar() - 'a'
        return if (idx in 0..25) nearbyKeys[idx] else CharArray(0)
    }

    /** Returns all letters whose center is within [radius] key-widths of `(x, y)`, sorted closest-first. */
    fun keysNear(x: Float, y: Float, radius: Float = 1.45f): List<Char> {
        val hits = ArrayList<Pair<Char, Float>>(6)
        for (kc in allLetterCoords) {
            val d = hypot((kc.x - x).toDouble(), (kc.y - y).toDouble()).toFloat()
            if (d <= radius) {
                hits.add(kc.ch to d)
            }
        }
        if (hits.isEmpty()) {
            // Always return at least the closest key
            val closest = allLetterCoords.minByOrNull { kc ->
                hypot((kc.x - x).toDouble(), (kc.y - y).toDouble())
            }
            if (closest != null) return listOf(closest.ch)
        }
        hits.sortBy { it.second }
        return hits.map { it.first }
    }
}
