package com.nanovoice.app.training

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypingSessionTrackerTest {

    @Test
    fun `logs clean_word with tap coordinates prev_words and top-3 scored candidates`() {
        val emitted = ArrayList<TypingLogEvent>()
        var clock = 1_000L
        val tracker = TypingSessionTracker(
            nowProvider = { clock },
            onEmit = { emitted.add(it) }
        )

        tracker.startSession(
            appPkg = "com.whatsapp",
            orientation = "portrait",
            kbW = 1080,
            kbH = 720,
            loggingAllowed = true
        )

        tracker.onWordCharTyped("h", TapKeyMetrics(0.55f, 0.45f, -0.05f, 0.02f, eventTimeMs = 1_000L), nowMs = 1_000L)
        clock = 1_085L
        tracker.onWordCharTyped("i", TapKeyMetrics(0.75f, 0.20f, 0.12f, -0.04f, eventTimeMs = 1_085L), nowMs = 1_085L)
        clock = 1_150L
        tracker.onTapWordCommitted(
            rawTyped = "hi",
            committedWord = "hi",
            autocorrectApplied = false,
            candidates = listOf(
                CandidateScoreLog("hi", 12.4f),
                CandidateScoreLog("his", 10.1f),
                CandidateScoreLog("him", 9.8f)
            ),
            prevWords = listOf("say", "hello"),
            nowMs = 1_150L
        )
        tracker.flushPending()

        assertEquals(1, emitted.size)
        val ev = emitted.first()
        assertEquals(TrainingSchema.EVENT_CLEAN_WORD, ev.eventType)
        assertFalse(ev.isTypoOrCorrection)
        assertEquals(TrainingSchema.INPUT_TAP, ev.inputMethod)
        assertEquals("hi", ev.rawTyped)
        assertEquals("hi", ev.keystrokeTrace)
        assertEquals("hi", ev.committedWord)
        assertEquals("hi", ev.finalWord)
        assertFalse(ev.autocorrectApplied)
        assertFalse(ev.autocorrectReverted)
        assertEquals(listOf("say", "hello"), ev.prevWords)
        assertEquals(3, ev.candidates.size)
        assertEquals(2, ev.tapPoints.size)
        assertEquals(0L, ev.tapPoints[0].dtMs)
        assertEquals(85L, ev.tapPoints[1].dtMs)
        assertEquals("portrait", ev.orientation)
        assertEquals(1080, ev.kbW)
        assertEquals(720, ev.kbH)
    }

    @Test
    fun `logs typo_self_corrected for mid-word backspace and post-commit backspace retype`() {
        val emitted = ArrayList<TypingLogEvent>()
        var clock = 5_000L
        val tracker = TypingSessionTracker(
            nowProvider = { clock },
            onEmit = { emitted.add(it) }
        )
        tracker.startSession("com.notes", "portrait", 1080, 700, loggingAllowed = true)

        // 1. Mid-word backspace correction: t-h-r-<BS>-e-i-r
        tracker.onWordCharTyped("t", nowMs = clock)
        tracker.onWordCharTyped("h", nowMs = clock + 40)
        tracker.onWordCharTyped("r", nowMs = clock + 80)
        tracker.onMidWordBackspace(nowMs = clock + 140)
        tracker.onWordCharTyped("e", nowMs = clock + 200)
        tracker.onWordCharTyped("i", nowMs = clock + 250)
        tracker.onWordCharTyped("r", nowMs = clock + 300)
        tracker.onTapWordCommitted(
            rawTyped = "their",
            committedWord = "their",
            autocorrectApplied = false,
            candidates = emptyList(),
            prevWords = emptyList(),
            nowMs = clock + 350
        )

        // Start typing next word -> flushes "their"
        clock = 6_000L
        tracker.onWordCharTyped("h", nowMs = clock)
        tracker.onWordCharTyped("e", nowMs = clock + 40)
        tracker.onWordCharTyped("l", nowMs = clock + 80)
        tracker.onWordCharTyped("o", nowMs = clock + 120)
        tracker.onTapWordCommitted(
            rawTyped = "helo",
            committedWord = "helo",
            autocorrectApplied = false,
            candidates = listOf(CandidateScoreLog("hello", 0.35f)),
            prevWords = listOf("their"),
            nowMs = clock + 180
        )

        // 2. Post-commit backspace + retype within 10s: delete "helo " and type "hello"
        clock = 7_500L
        tracker.onPostCommitBackspace(isWholeWordDelete = true, nowMs = clock)
        tracker.onWordCharTyped("h", nowMs = clock + 50)
        tracker.onWordCharTyped("e", nowMs = clock + 90)
        tracker.onWordCharTyped("l", nowMs = clock + 130)
        tracker.onWordCharTyped("l", nowMs = clock + 170)
        tracker.onWordCharTyped("o", nowMs = clock + 210)
        tracker.onTapWordCommitted(
            rawTyped = "hello",
            committedWord = "hello",
            autocorrectApplied = false,
            candidates = emptyList(),
            prevWords = listOf("their"),
            nowMs = clock + 250
        )

        assertEquals(2, emitted.size)
        val first = emitted[0]
        assertEquals(TrainingSchema.EVENT_TYPO_SELF_CORRECTED, first.eventType)
        assertTrue(first.isTypoOrCorrection)
        assertEquals("thr<BS>eir", first.keystrokeTrace)
        assertEquals("their", first.finalWord)

        val second = emitted[1]
        assertEquals(TrainingSchema.EVENT_TYPO_SELF_CORRECTED, second.eventType)
        assertTrue(second.isTypoOrCorrection)
        assertEquals("helo", second.rawTyped)
        assertEquals("helo", second.committedWord)
        assertEquals("hello", second.finalWord)
        assertTrue(second.keystrokeTrace.contains("<BS_WORD>"))
    }

    @Test
    fun `distinguishes autocorrect_accepted from autocorrect_reverted on immediate backspace undo`() {
        val emitted = ArrayList<TypingLogEvent>()
        var clock = 10_000L
        val tracker = TypingSessionTracker(
            nowProvider = { clock },
            onEmit = { emitted.add(it) }
        )
        tracker.startSession("com.slack", "portrait", 1080, 700, loggingAllowed = true)

        // 1. Autocorrect accepted ("teh" -> "the")
        tracker.onTapWordCommitted(
            rawTyped = "teh",
            committedWord = "the",
            autocorrectApplied = true,
            candidates = listOf(CandidateScoreLog("the", 0.2f)),
            prevWords = emptyList(),
            nowMs = clock
        )

        // 2. Typing next word flushes #1 as autocorrect_accepted; now type Hinglish word "yaar"
        clock = 11_000L
        tracker.onWordCharTyped("y", nowMs = clock)
        tracker.onWordCharTyped("a", nowMs = clock + 30)
        tracker.onWordCharTyped("a", nowMs = clock + 60)
        tracker.onWordCharTyped("r", nowMs = clock + 90)
        tracker.onTapWordCommitted(
            rawTyped = "yaar",
            committedWord = "year",
            autocorrectApplied = true,
            candidates = listOf(CandidateScoreLog("year", 0.4f)),
            prevWords = listOf("the"),
            nowMs = clock + 120
        )

        // User immediately taps Backspace to undo "year" -> "yaar", then commits "yaar"
        clock = 11_500L
        tracker.onAutocorrectRevertedByBackspace("yaar", "year", nowMs = clock)
        tracker.onTapWordCommitted(
            rawTyped = "yaar",
            committedWord = "yaar",
            autocorrectApplied = false,
            candidates = emptyList(),
            prevWords = listOf("the"),
            nowMs = clock + 200
        )

        assertEquals(2, emitted.size)
        val accepted = emitted[0]
        assertEquals(TrainingSchema.EVENT_AUTOCORRECT_ACCEPTED, accepted.eventType)
        assertTrue(accepted.isTypoOrCorrection)
        assertTrue(accepted.autocorrectApplied)
        assertFalse(accepted.autocorrectReverted)
        assertEquals("teh", accepted.rawTyped)
        assertEquals("the", accepted.finalWord)

        val reverted = emitted[1]
        assertEquals(TrainingSchema.EVENT_AUTOCORRECT_REVERTED, reverted.eventType)
        assertTrue(reverted.isTypoOrCorrection)
        assertTrue(reverted.autocorrectApplied)
        assertTrue(reverted.autocorrectReverted)
        assertEquals("yaar", reverted.rawTyped)
        assertEquals("year", reverted.committedWord)
        assertEquals("yaar", reverted.finalWord)
    }

    @Test
    fun `swipe downsamples path to max 32 points and logs swipe_accepted vs swipe_corrected`() {
        val emitted = ArrayList<TypingLogEvent>()
        var clock = 20_000L
        val tracker = TypingSessionTracker(
            nowProvider = { clock },
            onEmit = { emitted.add(it) }
        )
        tracker.startSession("com.whatsapp", "portrait", 1080, 700, loggingAllowed = true)

        val densePath = (0 until 80).map { i ->
            SwipePointLog(nx = i / 79f, ny = 0.5f, dtMs = i * 5L)
        }

        // 1. Clean accepted swipe
        tracker.onSwipeCommitted(
            committedWord = "hello",
            candidates = listOf(
                CandidateScoreLog("hello", 0.12f),
                CandidateScoreLog("help", 0.45f),
                CandidateScoreLog("held", 0.61f)
            ),
            rawSwipePath = densePath,
            prevWords = emptyList(),
            nowMs = clock
        )

        // 2. Second swipe swapped to candidate #2 -> swipe_corrected
        clock = 21_000L
        tracker.onSwipeCommitted(
            committedWord = "world",
            candidates = listOf(
                CandidateScoreLog("world", 0.15f),
                CandidateScoreLog("would", 0.19f)
            ),
            rawSwipePath = densePath,
            prevWords = listOf("hello"),
            nowMs = clock
        )
        tracker.onSwipeCandidateSwapped("would", nowMs = clock + 400L)
        tracker.flushPending()

        assertEquals(2, emitted.size)
        val swAccepted = emitted[0]
        assertEquals(TrainingSchema.EVENT_SWIPE_ACCEPTED, swAccepted.eventType)
        assertFalse(swAccepted.isTypoOrCorrection)
        assertEquals(TrainingSchema.INPUT_SWIPE, swAccepted.inputMethod)
        assertEquals(32, swAccepted.swipePath.size)
        assertEquals(0f, swAccepted.swipePath.first().nx, 1e-4f)
        assertEquals(1f, swAccepted.swipePath.last().nx, 1e-4f)
        assertEquals(395L, swAccepted.swipePath.last().dtMs)

        val swCorrected = emitted[1]
        assertEquals(TrainingSchema.EVENT_SWIPE_CORRECTED, swCorrected.eventType)
        assertTrue(swCorrected.isTypoOrCorrection)
        assertEquals("world", swCorrected.committedWord)
        assertEquals("would", swCorrected.finalWord)
    }

    @Test
    fun `sensitive field or disabled logging emits zero events`() {
        val emitted = ArrayList<TypingLogEvent>()
        val tracker = TypingSessionTracker(onEmit = { emitted.add(it) })

        tracker.startSession("com.x8bit.bitwarden", "portrait", 1080, 700, loggingAllowed = false)
        tracker.onWordCharTyped("s")
        tracker.onWordCharTyped("e")
        tracker.onTapWordCommitted("se", "se", false, emptyList(), emptyList())
        tracker.flushPending()

        assertTrue(emitted.isEmpty())
    }

    @Test
    fun `unfinished taps and backspaces do not cross editor sessions`() {
        val events = ArrayList<TypingLogEvent>()
        val tracker = TypingSessionTracker(onEmit = { events.add(it) })
        tracker.startSession("first", "portrait", 600, 300, true)
        tracker.onWordCharTyped("old", TapKeyMetrics(0f, 0f, 0f, 0f, 1L))
        tracker.onMidWordBackspace()
        tracker.startSession("second", "portrait", 600, 300, true)
        tracker.onWordCharTyped("new")
        tracker.onTapWordCommitted("new", "new", false, emptyList(), emptyList())
        tracker.flushPending()
        assertEquals("new", events.single().keystrokeTrace)
        assertTrue(events.single().tapPoints.isEmpty())
        assertEquals(TrainingSchema.EVENT_CLEAN_WORD, events.single().eventType)
    }
}
