package com.nanovoice.app.keyboard.swipe

import com.nanovoice.app.keyboard.dict.DictionaryEntry
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class SwipePoint(val x: Float, val y: Float)

data class ScoredSwipeCandidate(val word: String, val score: Float)

/**
 * SHARK2-inspired continuous gesture (swipe-to-type / glide typing) decoder.
 *
 * Precomputes resampled location + shape-normalized templates for top dictionary words
 * indexed by (firstChar, lastChar) buckets for <5ms decoding on mobile CPUs.
 *
 * Pure Kotlin (zero Android dependencies) so it can be thoroughly unit-tested on JVM.
 */
class SwipeDecoder {

    private class WordTemplate(
        val word: String,
        val collapsedChars: CharArray,
        val logFreq: Float,
        val pathLength: Float,
        val locationPts: FloatArray, // 2 * SAMPLE_COUNT interleaved (x, y)
        val shapePts: FloatArray     // 2 * SAMPLE_COUNT scale/translation-normalized (x, y)
    )

    @Volatile
    var isReady: Boolean = false
        private set

    private var templates: Array<WordTemplate> = emptyArray()
    private var buckets: Array<IntArray> = Array(26 * 26) { IntArray(0) }

    fun buildTemplates(entries: List<DictionaryEntry>, maxWords: Int = 20_000) {
        val list = ArrayList<WordTemplate>(min(entries.size, maxWords))
        val bucketLists = Array(26 * 26) { ArrayList<Int>(16) }
        val seenWords = HashSet<String>(min(entries.size, maxWords) * 4 / 3 + 16)

        var count = 0
        for (entry in entries) {
            if (count >= maxWords) break
            val w = entry.word.lowercase()
            if (w.length < 2) continue
            // Build pure-letter geometry (stripping apostrophe for swipe path, e.g. "don't" -> path "dont")
            val letters = w.filter { it in 'a'..'z' }
            if (letters.length < 2) continue
            if (!seenWords.add(w)) continue

            // Collapse consecutive duplicate letters ("hello" -> "helo") since finger rests on 'l'
            val collapsed = StringBuilder(letters.length)
            for (c in letters) {
                if (collapsed.isEmpty() || collapsed[collapsed.length - 1] != c) {
                    collapsed.append(c)
                }
            }
            if (collapsed.length < 2) continue

            val rawPts = ArrayList<SwipePoint>(collapsed.length)
            var valid = true
            for (i in 0 until collapsed.length) {
                val kc = QwertyGeometry.coordOf(collapsed[i])
                if (kc == null) {
                    valid = false
                    break
                }
                rawPts.add(SwipePoint(kc.x, kc.y))
            }
            if (!valid) continue

            val pathLen = polylineLength(rawPts)
            val locPts = resamplePolyline(rawPts, SAMPLE_COUNT)
            val shpPts = normalizeShape(locPts)

            val idx = list.size
            val firstIdx = collapsed[0] - 'a'
            val lastIdx = collapsed[collapsed.length - 1] - 'a'
            val tpl = WordTemplate(
                word = w,
                collapsedChars = collapsed.toString().toCharArray(),
                logFreq = ln(entry.frequency.coerceAtLeast(1).toDouble() + 1.0).toFloat(),
                pathLength = pathLen,
                locationPts = locPts,
                shapePts = shpPts
            )
            list.add(tpl)
            bucketLists[firstIdx * 26 + lastIdx].add(idx)
            count++
        }

        templates = list.toTypedArray()
        buckets = Array(26 * 26) { bucketLists[it].toIntArray() }
        isReady = true
    }

    /**
     * Decodes a swipe path in normalized [QwertyGeometry] coordinates and returns top [limit] words.
     */
    fun decode(rawPath: List<SwipePoint>, limit: Int = 3): List<String> =
        decodeWithScores(rawPath, limit).map { it.word }

    /**
     * Decodes a swipe path and returns top [limit] words along with their SHARK2 rank scores
     * (lower score = stronger match).
     */
    fun decodeWithScores(rawPath: List<SwipePoint>, limit: Int = 3): List<ScoredSwipeCandidate> {
        if (!isReady || limit <= 0 || rawPath.size < 2) return emptyList()

        // Drop any non-finite coordinates defensively
        val finitePath = if (rawPath.all { it.x.isFinite() && it.y.isFinite() }) {
            rawPath
        } else {
            rawPath.filter { it.x.isFinite() && it.y.isFinite() }
        }
        if (finitePath.size < 2) return emptyList()

        // Smooth & dedupe noisy micro-jitter points
        val cleaned = cleanPath(finitePath)
        if (cleaned.size < 2) return emptyList()

        val inputLen = polylineLength(cleaned)
        if (inputLen < 0.45f) return emptyList()

        val startPt = cleaned.first()
        val endPt = cleaned.last()

        val startKeys = QwertyGeometry.keysNear(startPt.x, startPt.y, START_END_RADIUS)
        val endKeys = QwertyGeometry.keysNear(endPt.x, endPt.y, START_END_RADIUS)

        // Reject paths that start or end far outside the QWERTY letter grid
        val minStartDist = startKeys.minOfOrNull { sk ->
            val sc = QwertyGeometry.coordOf(sk)!!
            hypot((sc.x - startPt.x).toDouble(), (sc.y - startPt.y).toDouble()).toFloat()
        } ?: Float.POSITIVE_INFINITY
        val minEndDist = endKeys.minOfOrNull { ek ->
            val ec = QwertyGeometry.coordOf(ek)!!
            hypot((ec.x - endPt.x).toDouble(), (ec.y - endPt.y).toDouble()).toFloat()
        } ?: Float.POSITIVE_INFINITY
        if (minStartDist > MAX_ENDPOINT_OFF_GRID_DIST || minEndDist > MAX_ENDPOINT_OFF_GRID_DIST) {
            return emptyList()
        }

        val inputLoc = resamplePolyline(cleaned, SAMPLE_COUNT)
        val inputShape = normalizeShape(inputLoc)
        val turningPoints = extractTurningPoints(cleaned)
        val dpPrev = FloatArray(SAMPLE_COUNT)
        val dpCur = FloatArray(SAMPLE_COUNT)

        val tplArr = templates
        val bktArr = buckets
        val scored = ArrayList<Pair<String, Float>>(128)

        for (sk in startKeys) {
            val sIdx = sk - 'a'
            val sCoord = QwertyGeometry.coordOf(sk)!!
            val startDist = hypot((sCoord.x - startPt.x).toDouble(), (sCoord.y - startPt.y).toDouble()).toFloat()

            for (ek in endKeys) {
                val eIdx = ek - 'a'
                val eCoord = QwertyGeometry.coordOf(ek)!!
                val endDist = hypot((eCoord.x - endPt.x).toDouble(), (eCoord.y - endPt.y).toDouble()).toFloat()

                val ids = bktArr[sIdx * 26 + eIdx]
                for (id in ids) {
                    val tpl = tplArr[id]

                    // Fast length-ratio prune (generous for curved/fast thumb paths)
                    val lenDiff = abs(tpl.pathLength - inputLen)
                    if (lenDiff > max(5.5f, inputLen * 0.90f)) continue

                    // 1. Location channel distance (weighted heavier at endpoints)
                    val locDist = meanPointDistance(inputLoc, tpl.locationPts)

                    // 2. Shape channel distance (translation + scale invariant)
                    val shapeDist = meanPointDistance(inputShape, tpl.shapePts)

                    // 3. Exact DP monotonic key-anchor alignment along resampled path
                    //    (immune to return strokes crossing over earlier letters like "thanks"!)
                    val anchorPenalty = orderedAnchorPenalty(inputLoc, tpl.collapsedChars, dpPrev, dpCur)

                    // 4. Turning-point (corner) alignment penalty: sharp corners in finger path should match letters in word
                    val cornerPenalty = turningPointPenalty(turningPoints, tpl.collapsedChars)

                    // 5. Endpoint proximity + length similarity
                    val endpointPenalty = (startDist + endDist) * 0.72f
                    val lengthPenalty = (lenDiff / max(2.0f, inputLen)) * 0.55f

                    // 6. Frequency prior (scaled so geometric fit dominates, frequency resolves close ties)
                    val freqBonus = tpl.logFreq * 0.115f

                    val totalScore =
                        locDist * 1.35f +
                            shapeDist * 0.75f +
                            anchorPenalty * 1.10f +
                            cornerPenalty * 0.45f +
                            endpointPenalty +
                            lengthPenalty -
                            freqBonus

                    scored.add(tpl.word to totalScore)
                }
            }
        }

        if (scored.isEmpty()) return emptyList()
        scored.sortBy { it.second }

        val out = ArrayList<ScoredSwipeCandidate>(limit)
        for ((word, score) in scored) {
            val cleanedWord = word.trim()
            if (cleanedWord.isNotEmpty() && out.none { it.word == cleanedWord }) {
                out.add(ScoredSwipeCandidate(cleanedWord, score))
                if (out.size >= limit) break
            }
        }
        return out
    }

    companion object {
        private const val SAMPLE_COUNT = 24
        private const val START_END_RADIUS = 1.65f
        private const val MAX_ENDPOINT_OFF_GRID_DIST = 2.25f

        internal fun cleanPath(raw: List<SwipePoint>): List<SwipePoint> {
            val dedup = ArrayList<SwipePoint>(raw.size)
            dedup.add(raw[0])
            for (i in 1 until raw.size) {
                val prev = dedup[dedup.size - 1]
                val cur = raw[i]
                val d = hypot((cur.x - prev.x).toDouble(), (cur.y - prev.y).toDouble()).toFloat()
                if (d >= 0.08f || i == raw.lastIndex) {
                    dedup.add(cur)
                }
            }
            if (dedup.size <= 3) return dedup

            // Light 3-point moving average keeping endpoints exact
            val smoothed = ArrayList<SwipePoint>(dedup.size)
            smoothed.add(dedup.first())
            for (i in 1 until dedup.size - 1) {
                val p0 = dedup[i - 1]
                val p1 = dedup[i]
                val p2 = dedup[i + 1]
                smoothed.add(
                    SwipePoint(
                        x = p0.x * 0.2f + p1.x * 0.6f + p2.x * 0.2f,
                        y = p0.y * 0.2f + p1.y * 0.6f + p2.y * 0.2f
                    )
                )
            }
            smoothed.add(dedup.last())
            return smoothed
        }

        internal fun polylineLength(pts: List<SwipePoint>): Float {
            var total = 0f
            for (i in 1 until pts.size) {
                total += hypot(
                    (pts[i].x - pts[i - 1].x).toDouble(),
                    (pts[i].y - pts[i - 1].y).toDouble()
                ).toFloat()
            }
            return total
        }

        internal fun resamplePolyline(pts: List<SwipePoint>, count: Int): FloatArray {
            val out = FloatArray(count * 2)
            if (pts.isEmpty()) return out
            if (pts.size == 1) {
                for (i in 0 until count) {
                    out[i * 2] = pts[0].x
                    out[i * 2 + 1] = pts[0].y
                }
                return out
            }

            val totalLen = polylineLength(pts)
            if (totalLen < 1e-5f) {
                for (i in 0 until count) {
                    out[i * 2] = pts[0].x
                    out[i * 2 + 1] = pts[0].y
                }
                return out
            }

            val step = totalLen / (count - 1)
            out[0] = pts[0].x
            out[1] = pts[0].y

            var segIdx = 0
            var segStartDist = 0f
            var segLen = hypot(
                (pts[1].x - pts[0].x).toDouble(),
                (pts[1].y - pts[0].y).toDouble()
            ).toFloat()

            for (k in 1 until count - 1) {
                val targetDist = k * step
                while (segIdx < pts.size - 2 && segStartDist + segLen < targetDist) {
                    segStartDist += segLen
                    segIdx++
                    segLen = hypot(
                        (pts[segIdx + 1].x - pts[segIdx].x).toDouble(),
                        (pts[segIdx + 1].y - pts[segIdx].y).toDouble()
                    ).toFloat()
                }
                val t = if (segLen > 1e-6f) ((targetDist - segStartDist) / segLen).coerceIn(0f, 1f) else 0f
                val a = pts[segIdx]
                val b = pts[segIdx + 1]
                out[k * 2] = a.x + (b.x - a.x) * t
                out[k * 2 + 1] = a.y + (b.y - a.y) * t
            }

            out[(count - 1) * 2] = pts.last().x
            out[(count - 1) * 2 + 1] = pts.last().y
            return out
        }

        private fun normalizeShape(pts: FloatArray): FloatArray {
            val n = pts.size / 2
            var minX = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            var sumX = 0f
            var sumY = 0f

            for (i in 0 until n) {
                val x = pts[i * 2]
                val y = pts[i * 2 + 1]
                sumX += x
                sumY += y
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }

            val cx = sumX / n
            val cy = sumY / n
            val scale = max(maxX - minX, maxY - minY).coerceAtLeast(1.0f)

            val out = FloatArray(pts.size)
            for (i in 0 until n) {
                out[i * 2] = (pts[i * 2] - cx) / scale
                out[i * 2 + 1] = (pts[i * 2 + 1] - cy) / scale
            }
            return out
        }

        private fun meanPointDistance(a: FloatArray, b: FloatArray): Float {
            val n = a.size / 2
            var sum = 0f
            var weightSum = 0f
            for (i in 0 until n) {
                val dx = a[i * 2] - b[i * 2]
                val dy = a[i * 2 + 1] - b[i * 2 + 1]
                val d = sqrt(dx * dx + dy * dy)
                val w = if (i == 0 || i == n - 1) 1.8f else 1.0f
                sum += d * w
                weightSum += w
            }
            return sum / weightSum
        }

        /**
         * Optimal monotonic DP alignment measuring whether every internal letter of the candidate
         * word is passed near *in sequential order* along the resampled path.
         * Unlike greedy scanning, this never gets fooled when a return stroke crosses closer to an
         * earlier letter later in the path (e.g. "thanks": t->h->a->n->k->s crossing back over 'h').
         */
        private fun orderedAnchorPenalty(
            resampledLoc: FloatArray,
            chars: CharArray,
            dpPrev: FloatArray,
            dpCur: FloatArray
        ): Float {
            val internalCount = chars.size - 2
            if (internalCount <= 0) return 0f
            val k = resampledLoc.size / 2
            dpPrev.fill(0f)

            for (cIdx in 1 until chars.size - 1) {
                val kc = QwertyGeometry.coordOf(chars[cIdx]) ?: continue
                var runMin = Float.POSITIVE_INFINITY
                for (p in 0 until k) {
                    val prevVal = dpPrev[p]
                    if (prevVal < runMin) runMin = prevVal
                    val dx = resampledLoc[p * 2] - kc.x
                    val dy = resampledLoc[p * 2 + 1] - kc.y
                    val d = sqrt(dx * dx + dy * dy)
                    val excess = if (d > 0.65f) d - 0.65f else 0f
                    dpCur[p] = runMin + excess
                }
                System.arraycopy(dpCur, 0, dpPrev, 0, k)
            }

            var best = Float.POSITIVE_INFINITY
            for (p in 0 until k) {
                if (dpPrev[p] < best) best = dpPrev[p]
            }
            return best / internalCount.coerceAtLeast(1)
        }

        /**
         * Extracts sharp turning points (direction change > ~42 degrees) along the user's swipe path.
         */
        private fun extractTurningPoints(path: List<SwipePoint>): List<SwipePoint> {
            if (path.size < 3) return emptyList()
            val corners = ArrayList<SwipePoint>(6)
            for (i in 1 until path.size - 1) {
                val prev = path[i - 1]
                val cur = path[i]
                val next = path[i + 1]
                val v1x = cur.x - prev.x
                val v1y = cur.y - prev.y
                val v2x = next.x - cur.x
                val v2y = next.y - cur.y
                val l1 = hypot(v1x.toDouble(), v1y.toDouble()).toFloat()
                val l2 = hypot(v2x.toDouble(), v2y.toDouble()).toFloat()
                if (l1 < 0.25f || l2 < 0.25f) continue
                val cosAngle = (v1x * v2x + v1y * v2y) / (l1 * l2)
                if (cosAngle < 0.72f) { // > ~44 degree turn
                    corners.add(cur)
                }
            }
            return corners
        }

        /**
         * Penalizes candidate words that fail to explain a sharp corner in the user's finger path.
         */
        private fun turningPointPenalty(corners: List<SwipePoint>, chars: CharArray): Float {
            if (corners.isEmpty()) return 0f
            var sum = 0f
            for (corner in corners) {
                var minDist = Float.POSITIVE_INFINITY
                for (c in chars) {
                    val kc = QwertyGeometry.coordOf(c) ?: continue
                    val d = hypot((corner.x - kc.x).toDouble(), (corner.y - kc.y).toDouble()).toFloat()
                    if (d < minDist) minDist = d
                }
                if (minDist > 0.85f) {
                    sum += (minDist - 0.85f)
                }
            }
            return sum / corners.size
        }
    }
}
