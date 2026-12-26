package com.nanovoice.app.audio

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

class StreamingVoiceSegmenterTest {

    private fun speechFrame(frameIndex: Int, samples: Int = 320): FloatArray {
        val sr = 16_000
        return FloatArray(samples) { i ->
            val t = (frameIndex * samples + i).toDouble() / sr
            (0.25 * sin(2.0 * PI * 320.0 * t)).toFloat()
        }
    }

    private fun silentFrame(samples: Int = 320): FloatArray = FloatArray(samples) { 0.0004f }

    @Test
    fun `pure silence produces no triggers and null flush`() {
        val seg = StreamingVoiceSegmenter()
        for (i in 0 until 150) { // 3 seconds silence
            assertEquals(StreamSegmentAction.None, seg.onFrame(silentFrame()))
        }
        assertNull(seg.flushFinal())
    }

    @Test
    fun `emits periodic partials while speaking, brief pause partial, and commits on 1s silence pause`() {
        val seg = StreamingVoiceSegmenter()

        // 0.5s leading silence (pre-roll)
        repeat(25) {
            assertEquals(StreamSegmentAction.None, seg.onFrame(silentFrame()))
        }

        // 1.6s of continuous speech (80 x 20ms frames) -> should emit 1 periodic RunPartial around 700ms
        val partials = ArrayList<StreamSegmentAction.RunPartial>()
        for (i in 0 until 80) {
            val action = seg.onFrame(speechFrame(i))
            if (action is StreamSegmentAction.RunPartial) {
                partials.add(action)
            }
        }
        assertEquals("Expected 1 periodic partial during 1.6s speech", 1, partials.size)
        assertEquals(1, partials[0].segmentId)
        // Must include pre-roll + speech (200ms + 700ms = 14,400 samples)
        assertEquals(14_400, partials[0].samples.size)

        // Another 0.3s of new speech -> not enough for 1.3s periodic trigger yet
        for (i in 80 until 95) {
            assertEquals(StreamSegmentAction.None, seg.onFrame(speechFrame(i)))
        }

        // 0.6s silence pause (30 frames) -> triggers brief-pause partial around 520ms (once!)
        var briefPartials = 0
        for (i in 0 until 30) {
            val action = seg.onFrame(silentFrame())
            if (action is StreamSegmentAction.RunPartial) briefPartials++
        }
        assertEquals("Expected exactly 1 brief-pause partial trigger", 1, briefPartials)

        // Continue silence another 0.5s (25 frames -> total 1.1s silence) -> commits segment 1!
        var commitAction: StreamSegmentAction.CommitSegment? = null
        for (i in 0 until 25) {
            val action = seg.onFrame(silentFrame())
            if (action is StreamSegmentAction.CommitSegment) {
                commitAction = action
            }
        }
        assertNotNull("Expected CommitSegment after ~1.0s silence pause", commitAction)
        assertEquals(1, commitAction!!.segmentId)
        assertEquals("Segment ID should advance to 2 after commit", 2, seg.activeSegmentId())

        // Speak a short 0.5s second utterance then flushFinal() on Stop
        for (i in 0 until 25) {
            seg.onFrame(speechFrame(i))
        }
        val finalCommit = seg.flushFinal()
        assertNotNull(finalCommit)
        assertEquals(2, finalCommit!!.segmentId)
        assertTrue(finalCommit.samples.size >= 8_000)
    }

    @Test
    fun `long uninterrupted speech splits cleanly at maxSegmentMs and preserves tail`() {
        val seg = StreamingVoiceSegmenter(maxSegmentMs = 4000L) // short cap for test speed
        var splitCommit: StreamSegmentAction.CommitSegment? = null
        // Feed 4.2s of speech (210 frames)
        for (i in 0 until 210) {
            val action = seg.onFrame(speechFrame(i))
            if (action is StreamSegmentAction.CommitSegment) {
                splitCommit = action
            }
        }
        assertNotNull("Expected automatic split commit at maxSegmentMs", splitCommit)
        assertEquals(1, splitCommit!!.segmentId)
        assertEquals(2, seg.activeSegmentId())
        // Tail audio should still be present in segment 2
        val tail = seg.flushFinal()
        assertNotNull("Expected carried-over tail in segment 2", tail)
        assertEquals(2, tail!!.segmentId)
    }

    @Test
    fun `coordinator coalesces rapid partials and commits final segment cleanly on stop`() = runTest {
        val inferenceCalls = AtomicInteger(0)
        val partialsReceived = ArrayList<String>()
        val commitsReceived = ArrayList<String>()
        var finishedCalled = false

        val seg = StreamingVoiceSegmenter(
            minPartialSpeechMs = 200L,
            partialIntervalMs = 200L,
            commitPauseMs = 600L
        )
        val coordinator = StreamingDictationCoordinator(
            scope = this,
            segmenter = seg,
            transcribeFn = { samples ->
                val n = inferenceCalls.incrementAndGet()
                delay(50L) // Simulate non-zero ONNX inference latency
                "seg_${samples.size}_call_$n"
            },
            onPartial = { partialsReceived.add(it) },
            onError = { throw it },
            onCommit = { _, text -> commitsReceived.add(text) },
            onFinished = { finishedCalled = true }
        )

        coordinator.start()

        // Rapidly blast 1.0s of speech frames (would generate 5 partial triggers synchronously!)
        for (i in 0 until 50) {
            coordinator.onAudioFrame(speechFrame(i))
        }
        // Immediately stop -> pending stale partials must be dropped and ONE final commit executed!
        coordinator.stopAndFinish()
        testScheduler.advanceUntilIdle()

        assertTrue("Coordinator must call onFinished after draining", finishedCalled)
        assertEquals("Should commit exactly 1 finalized segment", 1, commitsReceived.size)
        assertTrue(
            "Coalescing must prevent all 5 partials from piling up (calls=${inferenceCalls.get()})",
            inferenceCalls.get() <= 2
        )
    }

    @Test
    fun `quiet short speech survives but a single click does not`() {
        val seg = StreamingVoiceSegmenter()
        seg.onFrame(speechFrame(0))
        repeat(50) { assertEquals(StreamSegmentAction.None, seg.onFrame(silentFrame())) }
        repeat(7) { seg.onFrame(FloatArray(320) { 0.009f }) }
        assertNotNull(seg.flushFinal())
    }

    @Test
    fun `pause preview is reused only until speech resumes`() = runTest {
        for (resume in listOf(false, true)) {
            val committed = mutableListOf<Int>()
            var calls = 0
            val coordinator = StreamingDictationCoordinator(
                scope = this,
                transcribeFn = { ++calls },
                onPartial = {},
                onCommit = { _, result -> committed.add(result) },
                onError = { throw it },
                onFinished = {}
            )
            coordinator.start()
            repeat(55) { coordinator.onAudioFrame(speechFrame(it)) }
            repeat(30) { coordinator.onAudioFrame(silentFrame()) }
            testScheduler.runCurrent()
            assertEquals(1, calls)
            if (resume) repeat(10) { coordinator.onAudioFrame(speechFrame(it)) }
            repeat(25) { coordinator.onAudioFrame(silentFrame()) }
            coordinator.stopAndFinish()
            testScheduler.advanceUntilIdle()
            val expected = if (resume) 2 else 1
            assertEquals(expected, calls)
            assertEquals(listOf(expected), committed)
        }
    }

    @Test
    fun `stop supersedes in-flight preview and drains both commits once in order`() = runTest {
        val events = mutableListOf<String>()
        var cancelledPreview = false
        val coordinator = StreamingDictationCoordinator(
            scope = this,
            transcribeFn = { samples ->
                if (samples.size == 11200) {
                    try {
                        delay(10_000)
                        error("Preview was not cancelled")
                    } finally {
                        cancelledPreview = true
                    }
                }
                samples.size
            },
            onPartial = { events.add("stale") },
            onCommit = { _, size -> events.add(size.toString()) },
            onError = { throw it },
            onFinished = { events.add("done") }
        )
        coordinator.start()
        repeat(35) { coordinator.onAudioFrame(speechFrame(it)) }
        testScheduler.runCurrent()
        repeat(15) { coordinator.onAudioFrame(speechFrame(it)) }
        repeat(50) { coordinator.onAudioFrame(silentFrame()) }
        repeat(20) { coordinator.onAudioFrame(speechFrame(it)) }
        coordinator.stopAndFinish()
        coordinator.stopAndFinish()
        testScheduler.advanceUntilIdle()
        assertTrue(cancelledPreview)
        assertEquals(listOf("18560", "6400", "done"), events)
    }

    @Test
    fun `cancel during final inference never commits or finishes`() = runTest {
        val coordinator = StreamingDictationCoordinator(
            scope = this,
            transcribeFn = { delay(500); "cancelled" },
            onPartial = { error("unexpected preview") },
            onCommit = { _, _ -> error("unexpected commit") },
            onError = { throw it },
            onFinished = { error("unexpected finish") }
        )
        coordinator.start()
        repeat(15) { coordinator.onAudioFrame(speechFrame(it)) }
        coordinator.stopAndFinish()
        testScheduler.runCurrent()
        coordinator.cancel()
        testScheduler.advanceUntilIdle()
    }

    @Test
    fun `a failed preview never replaces a successful final pass`() = runTest {
        val events = mutableListOf<String>()
        var calls = 0
        val coordinator = StreamingDictationCoordinator(
            scope = this,
            transcribeFn = {
                if (++calls == 1) error("preview error")
                "final"
            },
            onPartial = { error("unexpected preview") },
            onCommit = { _, result -> events.add(result) },
            onPartialError = { events.add("retry") },
            onError = { throw it },
            onFinished = { events.add("done") }
        )
        coordinator.start()
        repeat(55) { coordinator.onAudioFrame(speechFrame(it)) }
        repeat(30) { coordinator.onAudioFrame(silentFrame()) }
        testScheduler.runCurrent()
        coordinator.stopAndFinish()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("retry", "final", "done"), events)
    }
}
