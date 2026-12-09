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
 * Includes [LayoutMapper] which calibrates exact pixel-to-normalized coordinate conversion
 * directly from the runtime laid-out key centers (`a..z`), making swipe decoding 100% invariant
 * to keyboard height, width, alignment, and number row toggle.
 */
object QwertyGeometry {
    const val ROW_STEP = 1.25f

    data class KeyCoord(val ch: Char, val x: Float, val y: Float)

    /**
     * Exact affine mapper calibrated from runtime laid-out `a..z` pixel centers.
     * Maps any raw touch coordinate `(px, py)` into canonical [QwertyGeometry] space.
     */
    class LayoutMapper(
        private val originX: Float,
        private val colStepPx: Float,
        private val row0Y: Float,
        private val rowStepPx: Float
    ) {
        fun mapPixel(px: Float, py: Float): SwipePoint {
            val nx = (px - originX) / colStepPx.coerceAtLeast(1f)
            val ny = ((py - row0Y) / rowStepPx.coerceAtLeast(1f)) * ROW_STEP
            return SwipePoint(nx, ny)
        }

        companion object {
            /**
             * Calibrates directly from actual laid-out letter key centers (`a..z`).
             * Works identically regardless of number row ON/OFF, height %, width %, or padding.
             */
            fun fromKeyCenters(centers: Map<Char, SwipePoint>): LayoutMapper? {
                val q = centers['q'] ?: return null
                val p = centers['p'] ?: return null
                val z = centers['z'] ?: return null
                val m = centers['m'] ?: return null

                val colStep = ((p.x - q.x) / 9f).takeIf { it > 1f } ?: return null
                val originX = q.x - 0.5f * colStep

                // Average row 0 Y across q..p and row 2 Y across z..m
                val row0Y = (q.y + p.y) * 0.5f
                val row2Y = (z.y + m.y) * 0.5f
                val rowStep = ((row2Y - row0Y) * 0.5f).takeIf { it > 1f } ?: colStep

                return LayoutMapper(
                    originX = originX,
                    colStepPx = colStep,
                    row0Y = row0Y,
                    rowStepPx = rowStep
                )
            }
        }
    }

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
     * direct horizontal neighbors (i-o, b-n, s-d) cost 0.36, diagonal/vertical neighbors (k-o, l-p) cost 0.44,
     * near keys cost 0.85, distant keys cost 1.15.
     */
    fun substitutionCost(a: Char, b: Char): Float {
        if (a == b) return 0f
        val d = distance(a, b)
        return when {
            d <= 1.12f -> 0.36f
            d <= 1.55f -> 0.44f
            d <= 2.05f -> 0.85f
            else -> 1.15f
        }
    }

    fun neighborsOf(ch: Char): CharArray {
        val idx = ch.lowercaseChar() - 'a'
        return if (idx in 0..25) nearbyKeys[idx] else CharArray(0)
    }

    /** Returns all letters whose center is within [radius] key-widths of `(x, y)`, sorted closest-first. */
    fun keysNear(x: Float, y: Float, radius: Float = 1.65f): List<Char> {
        val hits = ArrayList<Pair<Char, Float>>(8)
        for (kc in allLetterCoords) {
            val d = hypot((kc.x - x).toDouble(), (kc.y - y).toDouble()).toFloat()
            if (d <= radius) {
                hits.add(kc.ch to d)
            }
        }
        if (hits.isEmpty()) {
            val closest = allLetterCoords.minByOrNull { kc ->
                hypot((kc.x - x).toDouble(), (kc.y - y).toDouble())
            }
            if (closest != null) return listOf(closest.ch)
        }
        hits.sortBy { it.second }
        return hits.map { it.first }
    }
}
