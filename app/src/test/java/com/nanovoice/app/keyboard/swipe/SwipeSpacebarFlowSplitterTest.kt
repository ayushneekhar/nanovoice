package com.nanovoice.app.keyboard.swipe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeSpacebarFlowSplitterTest {

    // Simulated keyboard coordinates: letter rows in y = 0..300, spacebar in y = 300..400, x = 200..800
    private val spacebar = SwipeSpacebarFlowSplitter.SpacebarBounds(
        left = 200f,
        top = 300f,
        right = 800f,
        bottom = 400f
    )

    private fun norm(x: Float, y: Float) = SwipePoint(x / 100f, y / 100f)

    @Test
    fun `normal single-word swipe never triggers spacebar split`() {
        val splitter = SwipeSpacebarFlowSplitter()
        val pts = listOf(150f to 100f, 300f to 120f, 500f to 180f, 700f to 140f)
        for ((x, y) in pts) {
            val action = splitter.onSample(x, y, norm(x, y), spacebar)
            assertTrue(action is SwipeSpacebarFlowSplitter.Action.Continue)
        }
        val finalPath = splitter.finish(720f, 140f, norm(720f, 140f), spacebar)
        assertEquals(5, finalPath.size)
    }

    @Test
    fun `shallow top-edge graze of spacebar does not false-trigger a split`() {
        val splitter = SwipeSpacebarFlowSplitter()
        // Swipe bottom-row letters, graze 15% into spacebar (y = 315 < 330 deep threshold), return to letters
        val samples = listOf(
            300f to 260f,
            450f to 285f,
            500f to 315f, // shallow graze (< 30% of spacebar height)
            540f to 322f, // still shallow graze
            600f to 270f, // back up onto letter row
            700f to 200f
        )
        for ((x, y) in samples) {
            val action = splitter.onSample(x, y, norm(x, y), spacebar)
            assertTrue("Shallow graze must not split at ($x, $y)", action is SwipeSpacebarFlowSplitter.Action.Continue)
        }
        val finalPath = splitter.finish(720f, 190f, norm(720f, 190f), spacebar)
        // All samples including the shallow graze points are preserved in one continuous word
        assertEquals(7, finalPath.size)
    }

    @Test
    fun `deliberate dip into spacebar and return onto letters splits cleanly into two words`() {
        val splitter = SwipeSpacebarFlowSplitter()
        val boundaries = mutableListOf<List<SwipePoint>>()

        // Word 1 above spacebar
        val word1 = listOf(200f to 100f, 350f to 150f, 500f to 220f)
        for ((x, y) in word1) {
            assertTrue(splitter.onSample(x, y, norm(x, y), spacebar) is SwipeSpacebarFlowSplitter.Action.Continue)
        }

        // Deliberate dip 55% into spacebar
        assertTrue(splitter.onSample(500f, 315f, norm(500f, 315f), spacebar) is SwipeSpacebarFlowSplitter.Action.Continue)
        assertTrue(splitter.onSample(500f, 355f, norm(500f, 355f), spacebar) is SwipeSpacebarFlowSplitter.Action.Continue)

        // Glide back up above exit margin (300 - 14 = 286) onto word 2
        val exitAction = splitter.onSample(300f, 250f, norm(300f, 250f), spacebar)
        assertTrue("Expected WordBoundary when leaving spacebar", exitAction is SwipeSpacebarFlowSplitter.Action.WordBoundary)
        boundaries.add((exitAction as SwipeSpacebarFlowSplitter.Action.WordBoundary).completedWordPath)

        // Word 1 path must contain ONLY the 3 clean pre-spacebar points (no spacebar dip tail)
        assertEquals(3, boundaries[0].size)
        assertEquals(norm(500f, 220f), boundaries[0].last())

        // Continue word 2
        assertTrue(splitter.onSample(420f, 180f, norm(420f, 180f), spacebar) is SwipeSpacebarFlowSplitter.Action.Continue)
        assertTrue(splitter.onSample(600f, 120f, norm(600f, 120f), spacebar) is SwipeSpacebarFlowSplitter.Action.Continue)

        val word2 = splitter.finish(620f, 115f, norm(620f, 115f), spacebar)
        assertEquals(4, word2.size)
        assertEquals(norm(300f, 250f), word2.first())
    }

    @Test
    fun `continuous three-word flow through spacebar emits two boundaries and final word`() {
        val splitter = SwipeSpacebarFlowSplitter()
        val emitted = mutableListOf<List<SwipePoint>>()

        fun feed(x: Float, y: Float) {
            val action = splitter.onSample(x, y, norm(x, y), spacebar)
            if (action is SwipeSpacebarFlowSplitter.Action.WordBoundary) {
                emitted.add(action.completedWordPath)
            }
        }

        // Word 1
        feed(150f, 120f); feed(300f, 120f)
        // Spacebar 1
        feed(400f, 350f)
        // Word 2
        feed(250f, 200f); feed(500f, 150f)
        // Spacebar 2
        feed(520f, 360f)
        // Word 3
        feed(650f, 100f); feed(720f, 180f)

        val finalWord = splitter.finish(730f, 185f, norm(730f, 185f), spacebar)

        assertEquals(2, emitted.size)
        assertEquals(2, emitted[0].size)
        assertEquals(2, emitted[1].size)
        assertEquals(3, finalWord.size)
    }

    @Test
    fun `lifting finger on spacebar after deliberate dip emits clean pre-spacebar word`() {
        val splitter = SwipeSpacebarFlowSplitter()
        splitter.onSample(200f, 100f, norm(200f, 100f), spacebar)
        splitter.onSample(400f, 180f, norm(400f, 180f), spacebar)
        splitter.onSample(450f, 355f, norm(450f, 355f), spacebar)

        val finalWord = splitter.finish(460f, 360f, norm(460f, 360f), spacebar)
        assertEquals(2, finalWord.size)
        assertEquals(norm(400f, 180f), finalWord.last())
    }

    @Test
    fun `crossing below spacebar top outside horizontal bounds does not trigger split`() {
        val splitter = SwipeSpacebarFlowSplitter()
        splitter.onSample(700f, 200f, norm(700f, 200f), spacebar)
        splitter.onSample(850f, 260f, norm(850f, 260f), spacebar)
        // Over period/enter key (x = 880 > spacebar.right = 800)
        assertTrue(splitter.onSample(880f, 360f, norm(880f, 360f), spacebar) is SwipeSpacebarFlowSplitter.Action.Continue)
        assertTrue(splitter.onSample(820f, 220f, norm(820f, 220f), spacebar) is SwipeSpacebarFlowSplitter.Action.Continue)
        val finalWord = splitter.finish(800f, 200f, norm(800f, 200f), spacebar)
        assertEquals(5, finalWord.size)
    }
}
