package com.nanovoice.app.keyboard.swipe

import com.nanovoice.app.keyboard.dict.DictionaryEngine
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import kotlin.random.Random

class SwipeDecoderTest {

    companion object {
        private lateinit var decoder: SwipeDecoder

        private fun assetFile(name: String): File {
            val candidates = listOf(
                File("src/main/assets/$name"),
                File("app/src/main/assets/$name")
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Could not locate asset '$name'")
        }

        @BeforeClass
        @JvmStatic
        fun setUpClass() {
            val dict = DictionaryEngine()
            FileInputStream(assetFile("en_dict.txt")).use { en ->
                FileInputStream(assetFile("hinglish_dict.txt")).use { hi ->
                    dict.loadFromAutoStreams(en, hi, enableHinglish = true)
                }
            }
            decoder = SwipeDecoder()
            decoder.buildTemplates(dict.topWordsForSwipe(24_000))
        }

        /**
         * Generates a realistic human-like sampled finger path across QWERTY keys for [word],
         * adding subtle smooth curvature and optional endpoint/midpoint drift.
         */
        private fun simulateSwipePath(
            word: String,
            jitterScale: Float = 0.08f,
            yOffset: Float = 0f,
            seed: Int = word.hashCode()
        ): List<SwipePoint> {
            val rng = Random(seed)
            val collapsed = StringBuilder()
            for (c in word.lowercase()) {
                if (c in 'a'..'z' && (collapsed.isEmpty() || collapsed[collapsed.length - 1] != c)) {
                    collapsed.append(c)
                }
            }
            val anchors = collapsed.map { ch ->
                val kc = QwertyGeometry.coordOf(ch)!!
                val jx = (rng.nextFloat() * 2f - 1f) * jitterScale
                val jy = (rng.nextFloat() * 2f - 1f) * jitterScale + yOffset
                SwipePoint(kc.x + jx, kc.y + jy)
            }
            val path = ArrayList<SwipePoint>(anchors.size * 6)
            for (i in 0 until anchors.size - 1) {
                val a = anchors[i]
                val b = anchors[i + 1]
                val steps = 6
                for (s in 0 until steps) {
                    val t = s.toFloat() / steps
                    path.add(SwipePoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t))
                }
            }
            path.add(anchors.last())
            return path
        }
    }

    @Test
    fun `decodes common English words accurately as top-1 or top-3`() {
        val englishWords = listOf(
            "hello", "world", "quick", "android", "keyboard", "tomorrow",
            "thanks", "meeting", "because", "morning", "please", "working",
            "message", "definitely", "computer", "together", "schedule", "question",
            "phone", "today", "project", "awesome"
        )

        var top1Hits = 0
        for (word in englishWords) {
            val candidates = decoder.decode(simulateSwipePath(word), limit = 3)
            assertTrue(
                "Expected '$word' in top-3 swipe candidates, got $candidates",
                candidates.contains(word)
            )
            if (candidates.firstOrNull() == word) top1Hits++
        }

        // Expect very high top-1 accuracy (>85%) on clean human-jitter paths
        val minTop1 = (englishWords.size * 0.85).toInt()
        assertTrue(
            "Expected at least $minTop1/${englishWords.size} top-1 swipe hits, got $top1Hits",
            top1Hits >= minTop1
        )
    }

    @Test
    fun `decodes everyday Hinglish words accurately via swipe-to-type`() {
        val hinglishWords = listOf(
            "bhai", "nahi", "theek", "achha", "bahut", "abhi", "yaar", "ghar", "kal", "kuch", "chalo"
        )

        for (word in hinglishWords) {
            val candidates = decoder.decode(simulateSwipePath(word), limit = 3)
            assertTrue(
                "Expected Hinglish word '$word' in top-3 swipe candidates, got $candidates",
                candidates.contains(word)
            )
        }
    }

    @Test
    fun `decodes accurately via runtime LayoutMapper across different keyboard sizes and number row configs`() {
        data class ScreenConfig(
            val label: String,
            val screenWidthPx: Float,
            val heightPercent: Int,
            val showNumberRow: Boolean,
            val leftOffsetPx: Float
        )

        val configs = listOf(
            ScreenConfig("default_88h_100w_numON", 1080f, 88, true, 0f),
            ScreenConfig("compact_75h_80w_numOFF_right", 864f, 75, false, 216f),
            ScreenConfig("tall_115h_90w_numON_left", 972f, 115, true, 0f)
        )

        val targetWords = listOf(
            "the", "hello", "quick", "keyboard", "couple", "sure",
            "still", "other", "spaces", "disable", "accounts", "bhai", "kya", "testing"
        )
        val row0 = "qwertyuiop"
        val row1 = "asdfghjkl"
        val row2 = "zxcvbnm"

        for (cfg in configs) {
            // Simulate actual pixel key centers laid out by SwiftKeyKeyboardView
            val padH = 10f
            val usableW = cfg.screenWidthPx - padH * 2f
            val colW = usableW / 10f
            val rowH = 140f * (cfg.heightPercent / 100f)
            val vGap = 20f * (cfg.heightPercent / 100f)
            val firstLetterRowTop = 14f + if (cfg.showNumberRow) (rowH + vGap) else 0f

            val centers = HashMap<Char, SwipePoint>(26)
            for (i in row0.indices) {
                centers[row0[i]] = SwipePoint(
                    cfg.leftOffsetPx + padH + (i + 0.5f) * colW,
                    firstLetterRowTop + rowH * 0.5f
                )
            }
            for (i in row1.indices) {
                centers[row1[i]] = SwipePoint(
                    cfg.leftOffsetPx + padH + (i + 1.0f) * colW,
                    firstLetterRowTop + (rowH + vGap) + rowH * 0.5f
                )
            }
            for (i in row2.indices) {
                centers[row2[i]] = SwipePoint(
                    cfg.leftOffsetPx + padH + (i + 2.0f) * colW,
                    firstLetterRowTop + 2f * (rowH + vGap) + rowH * 0.5f
                )
            }

            val mapper = QwertyGeometry.LayoutMapper.fromKeyCenters(centers)!!

            for (word in targetWords) {
                val rng = Random(word.hashCode() + cfg.heightPercent)
                val collapsed = StringBuilder()
                for (c in word) {
                    if (collapsed.isEmpty() || collapsed[collapsed.length - 1] != c) collapsed.append(c)
                }
                val pixelAnchors = collapsed.map { ch ->
                    val pt = centers[ch]!!
                    SwipePoint(
                        pt.x + (rng.nextFloat() * 2f - 1f) * colW * 0.14f,
                        pt.y + (rng.nextFloat() * 2f - 1f) * rowH * 0.14f
                    )
                }
                val normPath = ArrayList<SwipePoint>()
                for (i in 0 until pixelAnchors.size - 1) {
                    val a = pixelAnchors[i]
                    val b = pixelAnchors[i + 1]
                    for (s in 0 until 6) {
                        val t = s / 6f
                        val px = a.x + (b.x - a.x) * t
                        val py = a.y + (b.y - a.y) * t
                        normPath.add(mapper.mapPixel(px, py))
                    }
                }
                normPath.add(mapper.mapPixel(pixelAnchors.last().x, pixelAnchors.last().y))

                val candidates = decoder.decode(normPath, limit = 3)
                assertTrue(
                    "Config ${cfg.label}: expected '$word' in top-3 swipe candidates, got $candidates",
                    candidates.contains(word)
                )
            }
        }
    }

    @Test
    fun `handles slight vertical user finger offset cleanly via shape channel`() {
        val testWords = listOf("hello", "android", "tomorrow", "meeting", "keyboard")
        for (word in testWords) {
            val shifted = simulateSwipePath(word, jitterScale = 0.12f, yOffset = 0.25f)
            val candidates = decoder.decode(shifted, limit = 3)
            assertTrue(
                "Expected '$word' in top-3 even with +0.25 key vertical offset, got $candidates",
                candidates.contains(word)
            )
        }
    }

    @Test
    fun `decodes realistic high-jitter human thumb swipes without Hinglish frequency hijack`() {
        val everydayWords = listOf(
            "sure", "still", "does", "other", "couple", "spaces",
            "accounts", "disable", "identify", "hello", "world", "thanks"
        )
        for (word in everydayWords) {
            val noisy = simulateSwipePath(word, jitterScale = 0.28f, seed = word.hashCode() * 31)
            val candidates = decoder.decode(noisy, limit = 3)
            assertTrue(
                "Expected '$word' in top-3 for noisy swipe, got $candidates",
                candidates.contains(word)
            )
            assertTrue(
                "Decoded candidates must never contain blank strings: $candidates",
                candidates.all { it.isNotBlank() }
            )
        }
        // Regression: "couple" must rank #1 instead of being outranked by Hinglish "chhupe"
        val coupleCandidates = decoder.decode(simulateSwipePath("couple", jitterScale = 0.25f), limit = 3)
        assertTrue(
            "Expected 'couple' as top-1 swipe candidate, got $coupleCandidates",
            coupleCandidates.firstOrNull() == "couple"
        )
    }

    @Test
    fun `invalid or degenerate swipe paths return empty list and never emit blank tokens`() {
        val unready = SwipeDecoder()
        assertTrue(unready.decode(simulateSwipePath("hello")).isEmpty())

        // Empty, single-point, micro-jitter, NaN, and far off-grid paths must all return empty
        assertTrue(decoder.decode(emptyList()).isEmpty())
        assertTrue(decoder.decode(listOf(SwipePoint(5f, 1.25f))).isEmpty())
        assertTrue(
            decoder.decode(listOf(SwipePoint(5.0f, 1.25f), SwipePoint(5.15f, 1.30f))).isEmpty()
        )
        assertTrue(
            decoder.decode(listOf(SwipePoint(Float.NaN, 1f), SwipePoint(3f, Float.POSITIVE_INFINITY))).isEmpty()
        )
        assertTrue(
            decoder.decode(listOf(SwipePoint(40f, 40f), SwipePoint(45f, 42f))).isEmpty()
        )
    }
}
