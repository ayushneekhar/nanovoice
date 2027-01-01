package com.nanovoice.app.training

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Chat apps clear the input box when the user taps their own Send button. Before this fix the
 * empty field was scored as `deleted_and_retyped` / `deleted_and_redictated` and the next message
 * was paired as `word_diffs` (99 + 93 such outcomes in the training export).
 */
class VoiceOutcomeSendDetectionTest {

    private var clock = 1_000_000L
    private val outcomes = ArrayList<VoiceOutcomeEvent>()
    private val tracker = VoiceOutcomeTracker(nowProvider = { clock }, onEmitOutcome = { outcomes.add(it) })

    private fun dictate(id: String, text: String, before: String = "", after: String = "") {
        tracker.onUtteranceInserted(
            utteranceId = id,
            rawAsrText = text.trim(),
            finalInsertedText = text,
            contextBefore = before,
            contextAfter = after,
            hadVoiceCommand = false,
            nowMs = clock
        )
    }

    @Test
    fun `app send clearing the field is sent clean and closes the utterance immediately`() {
        dictate("u1", " It's asking a couple questions.")
        clock += 3_000L
        tracker.onEditorSnapshot("", "")

        assertEquals(1, outcomes.size)
        val o = outcomes[0]
        assertEquals("u1", o.utteranceId)
        assertEquals(TrainingSchema.OUTCOME_ACCEPTED_CLEAN, o.outcome)
        assertFalse(o.asrMisunderstood)
        assertEquals("It's asking a couple questions.", o.userFinalText)
        assertTrue(o.wordDiffs.isEmpty())
        assertEquals(3_000L, o.latencyToOutcomeMs)
        assertNull(tracker.activeUtteranceId)

        // The next message is a new utterance, never a re-dictation of u1
        clock += 2_000L
        dictate("u2", "Let me know if there's anything else.")
        assertEquals(1, outcomes.size)
        assertEquals("u2", tracker.activeUtteranceId)
    }

    @Test
    fun `idle timeout after an unseen send is accepted clean, not deleted_and_retyped`() {
        dictate("u1", "Uploaded the screenshot")
        clock += 20_000L
        tracker.finalizeActive("", "", VoiceOutcomeFinalizeReason.IDLE_TIMEOUT, nowMs = clock)

        assertEquals(TrainingSchema.OUTCOME_ACCEPTED_CLEAN, outcomes.single().outcome)
        assertFalse(outcomes.single().asrMisunderstood)
        assertEquals("Uploaded the screenshot", outcomes.single().userFinalText)
    }

    @Test
    fun `sending then dictating the next message does not link a retry`() {
        dictate("u1", "Are the limits on one plan enough?")
        clock += 15_000L
        // Field was cleared by Send; next dictation starts in an empty box
        tracker.onUtteranceInserted(
            utteranceId = "u2",
            rawAsrText = "Let's say I had two plans",
            finalInsertedText = "Let's say I had two plans",
            contextBefore = "",
            contextAfter = "",
            hadVoiceCommand = false,
            editorBeforeForPrev = "",
            editorAfterForPrev = "",
            nowMs = clock
        )
        val o = outcomes.single()
        assertEquals("u1", o.utteranceId)
        assertEquals(TrainingSchema.OUTCOME_ACCEPTED_CLEAN, o.outcome)
        assertNull(o.retryUtteranceId)
        assertTrue(o.wordDiffs.isEmpty())
    }

    @Test
    fun `edits made before send are judged against what was sent`() {
        dictate("u1", "open tail scale on phone", before = "Msg: ")
        tracker.onUserBackspace(10)
        tracker.onUserTyped(9)
        tracker.onEditorSnapshot("Msg: open Tailscale on phone", "")
        clock += 2_000L
        tracker.onEditorSnapshot("", "")

        val o = outcomes.single()
        assertEquals(TrainingSchema.OUTCOME_PARTIAL_EDIT, o.outcome)
        assertTrue(o.asrMisunderstood)
        assertEquals(listOf(WordDiffLog("tail scale", "Tailscale")), o.wordDiffs)
        assertEquals("open Tailscale on phone", o.userFinalText)
    }

    @Test
    fun `backspacing the whole message is still a real delete`() {
        val text = "check jelly fin server"
        dictate("u1", text)
        tracker.onUserBackspace(text.length)
        tracker.onEditorSnapshot("", "")
        // Not finalized as sent: the user emptied the field themselves
        assertTrue(outcomes.isEmpty())
        assertEquals("u1", tracker.activeUtteranceId)

        clock += 3_000L
        tracker.onUtteranceInserted(
            utteranceId = "u2",
            rawAsrText = "check Jellyfin server",
            finalInsertedText = "check Jellyfin server",
            contextBefore = "",
            contextAfter = "",
            hadVoiceCommand = false,
            editorBeforeForPrev = "",
            editorAfterForPrev = "",
            nowMs = clock
        )
        val o = outcomes.single()
        assertEquals(TrainingSchema.OUTCOME_DELETED_AND_REDICTATED, o.outcome)
        assertEquals("u2", o.retryUtteranceId)
    }

    @Test
    fun `deleting most of it and retyping before send is deleted_and_retyped with the sent text`() {
        dictate("u1", "buy green apples now")
        tracker.onUserBackspace(20)
        tracker.onEditorSnapshot("", "")
        tracker.onUserTyped(19)
        tracker.onEditorSnapshot("deploy docker build", "")
        clock += 1_000L
        tracker.onEditorSnapshot("", "")

        val o = outcomes.single()
        assertEquals(TrainingSchema.OUTCOME_DELETED_AND_RETYPED, o.outcome)
        assertEquals("deploy docker build", o.userFinalText)
        assertNull(o.retryUtteranceId)
    }

    @Test
    fun `scratch that is never treated as a send`() {
        dictate("u1", "meet at five")
        tracker.onScratchThatDeletedPrevious()
        tracker.onEditorSnapshot("", "")
        assertTrue(outcomes.isEmpty())
    }

    @Test
    fun `text that stays in the field keeps the existing classification`() {
        dictate("u1", "hello world")
        tracker.onEditorSnapshot("hello world, how are you", "")
        clock += 20_000L
        tracker.finalizeActive("hello world, how are you", "", VoiceOutcomeFinalizeReason.IDLE_TIMEOUT, nowMs = clock)
        assertEquals(TrainingSchema.OUTCOME_ACCEPTED_CLEAN, outcomes.single().outcome)
    }

    @Test
    fun `missing anchors do not attach surrounding editor text to intact dictation`() {
        dictate("u1", "test phrase", before = "old heading: ", after = " old suffix")
        tracker.finalizeActive("new heading: test phrase", ", more", VoiceOutcomeFinalizeReason.SUBMIT)
        assertEquals(TrainingSchema.OUTCOME_ACCEPTED_CLEAN, outcomes.single().outcome)
        assertEquals("test phrase", outcomes.single().userFinalText)
        assertTrue(outcomes.single().wordDiffs.isEmpty())
    }

    @Test
    fun `a partial word or an explicit delete is not mistaken for intact dictation`() {
        for (text in listOf("a contest phrase", "test phrases")) {
            assertEquals(text, VoiceTextDiff.extractObservedSpan("test phrase", "", "", text, "", 0))
        }
        assertEquals("edit test phrase", VoiceTextDiff.extractObservedSpan(
            "test phrase", "", "", "edit test phrase", "", 1
        ))
    }

    @Test
    fun `field switch finishes once from the original editor snapshot`() {
        dictate("u1", "select green box")
        tracker.onUserBackspace(9)
        tracker.onEditorSnapshot("select blue box", "")
        tracker.finishFromSnapshot()
        tracker.finishFromSnapshot()
        assertEquals("select blue box", outcomes.single().userFinalText)
        assertEquals(TrainingSchema.OUTCOME_PARTIAL_EDIT, outcomes.single().outcome)
        assertNull(tracker.activeUtteranceId)
    }
}
