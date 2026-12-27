package com.nanovoice.app.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.10.0 regressions: text shown with the live toggle off, and a dead confirm button. */
@OptIn(ExperimentalCoroutinesApi::class)
class DictationTurnRegressionTest {

    /** Mirrors the keyboard: every frame is both recorded and offered to the coordinator. */
    private class Turn(
        scope: CoroutineScope,
        var live: Boolean,
        transcribe: suspend (FloatArray) -> String = { "n${it.size}" }
    ) {
        val events = mutableListOf<String>()
        val inputs = mutableListOf<Int>()
        private var recorded = FloatArray(0)
        private val coordinator = StreamingDictationCoordinator(
            scope = scope,
            transcribeFn = { inputs.add(it.size); transcribe(it) },
            onPartial = { events.add("partial:$it") },
            onCommit = { _, text -> events.add("commit:$text") },
            onError = { events.add("error") },
            onPartialError = { events.add("previewError") },
            onFinished = { events.add("done") },
            isLive = { live }
        ).also { it.start() }

        fun say(ms: Int, level: Float = 0.1f) = repeat(ms / 20) {
            val frame = FloatArray(320) { level }
            recorded += frame
            coordinator.onAudioFrame(frame)
        }

        fun pause(ms: Int) = say(ms, 0f)
        fun tick() = coordinator.stopAndFinish(recorded)
        val recordedSamples get() = recorded.size
    }

    private fun TestScope.turn(live: Boolean, transcribe: suspend (FloatArray) -> String = { "n${it.size}" }) =
        Turn(this, live, transcribe)

    @Test
    fun `toggle off shows nothing while speaking and transcribes the whole recording once on tick`() = runTest {
        val turn = turn(live = false)
        repeat(3) {
            turn.say(3000)
            runCurrent()
            turn.pause(1500)
            runCurrent()
        }
        turn.say(20_000) // Longer than the live segment split.
        advanceUntilIdle()
        assertEquals(emptyList<String>(), turn.events)
        assertEquals("No inference before the tick", emptyList<Int>(), turn.inputs)

        turn.tick()
        turn.tick()
        advanceUntilIdle()
        assertEquals(listOf("commit:n${turn.recordedSamples}", "done"), turn.events)
        assertEquals(listOf(turn.recordedSamples), turn.inputs)
    }

    @Test
    fun `turning the toggle off mid-turn holds text back until tick without losing any`() = runTest {
        val turn = turn(live = true) { delay(100); "n${it.size}" }
        turn.say(1000)
        runCurrent() // A preview is now in flight.
        turn.live = false
        advanceUntilIdle()
        turn.say(1000)
        turn.pause(1200)
        turn.say(1000)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), turn.events)

        turn.tick()
        advanceUntilIdle()
        assertEquals(2, turn.events.count { it.startsWith("commit:") })
        assertEquals("done", turn.events.last())
        assertEquals(3, turn.events.size)
    }

    @Test
    fun `tick after a long pause transcribes in both modes`() = runTest {
        for (live in listOf(false, true)) {
            val turn = turn(live)
            turn.say(400)
            turn.pause(900) // Not yet long enough for a live commit.
            advanceUntilIdle()
            turn.tick()
            advanceUntilIdle()
            assertEquals(1, turn.events.count { it.startsWith("commit:") })
            assertEquals("done", turn.events.last())
        }
    }

    @Test
    fun `tick mid-word during a slow preview runs the final pass on the full segment`() = runTest {
        val turn = turn(live = true) { delay(5_000); "n${it.size}" }
        turn.say(800)
        runCurrent()
        turn.say(400)
        turn.tick()
        advanceUntilIdle()
        assertEquals(listOf("commit:n19200", "done"), turn.events)
    }

    @Test
    fun `tick transcribes sparse quiet speech that the live segmenter discarded`() = runTest {
        val turn = turn(live = true)
        repeat(4) {
            turn.say(80, level = 0.009f)
            turn.pause(1200)
        }
        advanceUntilIdle()
        assertEquals(emptyList<String>(), turn.events)
        turn.tick()
        advanceUntilIdle()
        assertEquals(listOf("commit:n${turn.recordedSamples}", "done"), turn.events)
    }

    @Test
    fun `full recording is not repeated after live segments were committed`() = runTest {
        val turn = turn(live = true)
        turn.say(600)
        turn.pause(3000)
        advanceUntilIdle()
        turn.tick()
        advanceUntilIdle()
        assertEquals(1, turn.events.count { it.startsWith("commit:") })
    }

    @Test
    fun `failed previews still leave a working tick`() = runTest {
        var fail = true
        val turn = turn(live = true) { if (fail) error("busy") else "final" }
        turn.say(3000)
        advanceUntilIdle()
        assertTrue(turn.events.isNotEmpty() && turn.events.all { it == "previewError" })
        turn.events.clear()
        fail = false
        turn.tick()
        advanceUntilIdle()
        assertEquals(listOf("commit:final", "done"), turn.events)
    }

    @Test
    fun `failed final pass always releases the finalizing state`() = runTest {
        for (live in listOf(false, true)) {
            val turn = turn(live) { error("engine") }
            turn.say(400)
            turn.tick()
            advanceUntilIdle()
            assertEquals(listOf("error", "done"), turn.events)
        }
    }

    @Test
    fun `isolated mic errors reopen instead of ending the capture`() {
        val recovery = CaptureRecovery()
        repeat(50) {
            assertEquals(CaptureRecovery.Action.REOPEN, recovery.onRead(-6)) // ERROR_DEAD_OBJECT
            assertEquals(50L, recovery.backoffMs)
            assertEquals(CaptureRecovery.Action.CONSUME, recovery.onRead(320))
            repeat(19) { assertEquals(CaptureRecovery.Action.RETRY, recovery.onRead(0)) }
            assertEquals(CaptureRecovery.Action.CONSUME, recovery.onRead(320))
        }
    }

    @Test
    fun `capture gives up only after repeated failed reopens`() {
        val recovery = CaptureRecovery()
        val delays = List(CaptureRecovery.MAX_REOPENS) {
            assertEquals(CaptureRecovery.Action.REOPEN, recovery.onRead(-3))
            recovery.backoffMs
        }
        assertEquals(listOf(50L, 100L, 200L, 400L, 800L), delays)
        assertEquals(CaptureRecovery.Action.GIVE_UP, recovery.onRead(-3))

        val stalled = CaptureRecovery()
        repeat(19) { assertEquals(CaptureRecovery.Action.RETRY, stalled.onRead(0)) }
        assertEquals(CaptureRecovery.Action.REOPEN, stalled.onRead(0))
    }
}
