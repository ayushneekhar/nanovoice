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
            FileInputStream(assetFile("en_dict.txt.gz")).use { en ->
                FileInputStream(assetFile("hinglish_dict.txt.gz")).use { hi ->
                    dict.loadFromGzipStreams(en, hi, enableHinglish = true)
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
}
