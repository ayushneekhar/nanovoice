package com.nanovoice.app.training

import com.google.gson.JsonParser
import com.nanovoice.app.asr.OnnxTranscriptionEngine
import com.nanovoice.app.asr.TokenConfidenceAggregator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
import kotlin.math.PI
import kotlin.math.sin

class VoiceLoggerAndOutcomeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun makeSineWave(durationMs: Int, freqHz: Double = 440.0, amp: Float = 0.4f): FloatArray {
        val sampleRate = 16_000
        val n = (sampleRate * durationMs) / 1000
        return FloatArray(n) { i ->
            (sin(2.0 * PI * freqHz * i / sampleRate) * amp).toFloat()
        }
    }

    @Test
    fun `wav writer produces canonical 16kHz mono PCM16 RIFF header and samples`() {
        val wavFile = File(tempFolder.root, "test_clip.wav")
        val samples = FloatArray(1600) { i ->
            when (i) {
                0 -> 0f
                1 -> 1.0f
                2 -> -1.0f
                else -> 0.5f * sin(2.0 * PI * 440.0 * i / 16000.0).toFloat()
            }
        }

        WavAudioWriter.writePcm16MonoWav(samples, wavFile, sampleRate = 16_000)

        val bytes = wavFile.readBytes()
        assertEquals(44 + samples.size * 2, bytes.size)

        // Verify RIFF / WAVE / fmt / data header
        assertEquals("RIFF", String(bytes, 0, 4))
        assertEquals("WAVE", String(bytes, 8, 4))
        assertEquals("fmt ", String(bytes, 12, 4))
        assertEquals("data", String(bytes, 36, 4))

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + samples.size * 2, bb.getInt(4))   // chunkSize
        assertEquals(16, bb.getInt(16))                      // fmt size
        assertEquals(1.toShort(), bb.getShort(20))           // PCM format
        assertEquals(1.toShort(), bb.getShort(22))           // mono
        assertEquals(16_000, bb.getInt(24))                  // sampleRate
        assertEquals(32_000, bb.getInt(28))                  // byteRate
        assertEquals(2.toShort(), bb.getShort(32))           // blockAlign
        assertEquals(16.toShort(), bb.getShort(34))          // bitsPerSample
        assertEquals(samples.size * 2, bb.getInt(40))        // dataSize

        // Verify encoded sample values
        assertEquals(0.toShort(), bb.getShort(44))
        assertEquals(32767.toShort(), bb.getShort(46))
        assertEquals((-32767).toShort(), bb.getShort(48))
    }

    @Test
    fun `ring buffer evicts oldest clean WAV clips first and retains misunderstood clips longest`() = runTest {
        val logDir = tempFolder.newFolder("training_logs")
        // Each 500ms 16kHz PCM16 clip is ~16,044 bytes; set cap to 36 KB (holds ~2 clips + small JSONLs)
        var now = 1_700_000_000_000L
        val repo = TrainingLogRepository(
            rootDir = logDir,
            maxStorageBytes = 36_000L,
            pendingClipProtectionMs = 1_000L,
            nowProvider = { now }
        )

        val clip = makeSineWave(durationMs = 500)
        fun voiceEvent(uid: String, ts: Long) = VoiceLogEvent(
            utteranceId = uid,
            tsMs = ts,
            audioFile = "audio/$uid.wav",
            durationMs = 500L,
            rmsDb = -10.5f,
            peakAmp = 0.4f,
            appPkg = "com.whatsapp",
            modelId = "cohere-transcribe-2-nano",
            language = "en",
            transcriptMode = "clean",
            rawAsrText = "hello world",
            vocabReplacedText = "hello world",
            finalInsertedText = "hello world",
            voiceCommandApplied = false,
            avgTokenProb = 0.92f,
            minTokenProb = 0.81f
        )

        // Clip 1: oldest, MISUNDERSTOOD -> must be retained!
        val uid1 = repo.nextUtteranceId(now)
        repo.logVoiceEvent(voiceEvent(uid1, now), clip)
        repo.logVoiceOutcome(
            VoiceOutcomeEvent(
                utteranceId = uid1,
                tsMs = now + 500L,
                outcome = TrainingSchema.OUTCOME_PARTIAL_EDIT,
                asrMisunderstood = true,
                userFinalText = "hello Tailscale",
                wordDiffs = listOf(WordDiffLog("world", "Tailscale"))
            )
        )

        // Clip 2: newer, CLEAN/ACCEPTED -> should be evicted first when over cap!
        now += 5_000L
        val uid2 = repo.nextUtteranceId(now)
        repo.logVoiceEvent(voiceEvent(uid2, now), clip)
        repo.logVoiceOutcome(
            VoiceOutcomeEvent(
                utteranceId = uid2,
                tsMs = now + 500L,
                outcome = TrainingSchema.OUTCOME_ACCEPTED_CLEAN,
                asrMisunderstood = false,
                userFinalText = "hello world"
            )
        )

        // Clip 3: newest, MISUNDERSTOOD -> pushes disk usage over 36 KB, triggering eviction of uid2!
        now += 5_000L
        val uid3 = repo.nextUtteranceId(now)
        repo.logVoiceEvent(voiceEvent(uid3, now), clip)
        repo.logVoiceOutcome(
            VoiceOutcomeEvent(
                utteranceId = uid3,
                tsMs = now + 500L,
                outcome = TrainingSchema.OUTCOME_DELETED_AND_RETYPED,
                asrMisunderstood = true,
                userFinalText = "open Jellyfin"
            )
        )

        assertTrue(repo.flushBlocking())

        assertTrue("Oldest misunderstood clip ($uid1) must be retained", File(repo.audioDir, "$uid1.wav").exists())
        assertFalse("Clean clip ($uid2) must be evicted first", File(repo.audioDir, "$uid2.wav").exists())
        assertTrue("Newest misunderstood clip ($uid3) must be retained", File(repo.audioDir, "$uid3.wav").exists())
        assertTrue(repo.stats.value.diskUsageBytes <= 36_000L)
        assertEquals(2, repo.stats.value.voiceClipsCount)
        assertEquals(2, repo.stats.value.voiceMisunderstandingsCount)

        // Verify ZIP export & clearAll
        val zip = repo.exportToZip()
        assertNotNull(zip)
        assertTrue(zip!!.isFile)
        ZipFile(zip).use { zf ->
            assertNotNull(zf.getEntry("manifest.json"))
            assertNotNull(zf.getEntry(TrainingLogRepository.VOICE_EVENTS_FILENAME))
            assertNotNull(zf.getEntry(TrainingLogRepository.VOICE_OUTCOMES_FILENAME))
            assertNotNull(zf.getEntry("audio/$uid1.wav"))
        }

        repo.clearAll()
        assertEquals(0, repo.stats.value.voiceClipsCount)
        assertEquals(0L, repo.stats.value.diskUsageBytes)
        assertEquals(0, repo.stats.value.voiceMisunderstandingsCount)
        repo.shutdown()
    }

    @Test
    fun `repository redacts secrets in persisted JSONL and strips raw keystrokes for redacted tokens`() {
        val logDir = tempFolder.newFolder("redaction_logs")
        val repo = TrainingLogRepository(rootDir = logDir)

        repo.logTypingEvent(
            TypingLogEvent(
                tsMs = 1_000L,
                sessionId = "sess1",
                appPkg = "com.chrome",
                orientation = "portrait",
                kbW = 1080,
                kbH = 700,
                eventType = TrainingSchema.EVENT_CLEAN_WORD,
                isTypoOrCorrection = false,
                inputMethod = TrainingSchema.INPUT_TAP,
                rawTyped = "482910",
                keystrokeTrace = "482910",
                committedWord = "482910",
                finalWord = "482910",
                autocorrectApplied = false,
                autocorrectReverted = false,
                tapPoints = listOf(TapPointLog("4", 0.3f, 0.1f, 0f, 0f, 0L))
            )
        )
        assertTrue(repo.flushBlocking())

        val line = repo.typingEventsFile.readLines().single()
        val json = JsonParser.parseString(line).asJsonObject
        assertEquals(SecretRedactor.OTP_PLACEHOLDER, json.get("raw_typed").asString)
        assertEquals("", json.get("keystroke_trace").asString)
        assertEquals(0, json.getAsJsonArray("tap_points").size())
        repo.shutdown()
    }

    @Test
    fun `voice outcome tracker classifies clean partial_edit deleted_retyped redictated undo and empty`() {
        val outcomes = ArrayList<VoiceOutcomeEvent>()
        var clock = 100_000L
        val tracker = VoiceOutcomeTracker(
            nowProvider = { clock },
            onEmitOutcome = { outcomes.add(it) }
        )

        // 1. Clean acceptance even when user keeps typing afterward
        tracker.onUtteranceInserted(
            utteranceId = "u_1",
            rawAsrText = "hello world",
            finalInsertedText = "hello world",
            contextBefore = "",
            contextAfter = "",
            hadVoiceCommand = false,
            nowMs = clock
        )
        clock += 5_000L
        tracker.finalizeActive(
            currentEditorBefore = "hello world, how are you",
            currentEditorAfter = "",
            reason = VoiceOutcomeFinalizeReason.IDLE_TIMEOUT,
            nowMs = clock
        )

        // 2. Partial edit with multi-word diff ("tail scale" -> "Tailscale")
        clock += 1_000L
        tracker.onUtteranceInserted(
            utteranceId = "u_2",
            rawAsrText = "open tail scale on phone",
            finalInsertedText = "open tail scale on phone",
            contextBefore = "Msg: ",
            contextAfter = "",
            hadVoiceCommand = false,
            nowMs = clock
        )
        tracker.onUserBackspace(10)
        tracker.onUserTyped(9)
        clock += 4_000L
        tracker.finalizeActive(
            currentEditorBefore = "Msg: open Tailscale on phone",
            currentEditorAfter = "",
            reason = VoiceOutcomeFinalizeReason.SUBMIT,
            nowMs = clock
        )

        // 3. Deleted >60% and retyped
        clock += 1_000L
        tracker.onUtteranceInserted(
            utteranceId = "u_3",
            rawAsrText = "buy green apples now",
            finalInsertedText = "buy green apples now",
            contextBefore = "",
            contextAfter = "",
            hadVoiceCommand = false,
            nowMs = clock
        )
        tracker.onUserBackspace(20)
        tracker.onUserTyped(18)
        clock += 6_000L
        tracker.finalizeActive(
            currentEditorBefore = "deploy docker build",
            currentEditorAfter = "",
            reason = VoiceOutcomeFinalizeReason.IDLE_TIMEOUT,
            nowMs = clock
        )

        // 4. Deleted and immediately re-dictated -> links retry_utterance_id
        clock += 1_000L
        tracker.onUtteranceInserted(
            utteranceId = "u_4",
            rawAsrText = "check jelly fin server",
            finalInsertedText = "check jelly fin server",
            contextBefore = "",
            contextAfter = "",
            hadVoiceCommand = false,
            nowMs = clock
        )
        tracker.onUserBackspace(22)
        clock += 3_000L
        tracker.onUtteranceInserted(
            utteranceId = "u_5",
            rawAsrText = "check Jellyfin server",
            finalInsertedText = "check Jellyfin server",
            contextBefore = "",
            contextAfter = "",
            hadVoiceCommand = false,
            editorBeforeForPrev = "",
            editorAfterForPrev = "",
            nowMs = clock
        )

        // 5. Voice command undone via 1-tap Undo chip
        clock += 1_000L
        tracker.onVoiceCommandUndone("check Jellyfin new line", nowMs = clock)

        // 6. Empty / no speech when RMS indicates speech was present
        tracker.emitEmptyOrNoSpeech("u_6", speechDetectedByRms = true, nowMs = clock + 500L)

        assertEquals(6, outcomes.size)

        assertEquals(TrainingSchema.OUTCOME_ACCEPTED_CLEAN, outcomes[0].outcome)
        assertFalse(outcomes[0].asrMisunderstood)

        assertEquals(TrainingSchema.OUTCOME_PARTIAL_EDIT, outcomes[1].outcome)
        assertTrue(outcomes[1].asrMisunderstood)
        assertEquals(listOf(WordDiffLog("tail scale", "Tailscale")), outcomes[1].wordDiffs)

        assertEquals(TrainingSchema.OUTCOME_DELETED_AND_RETYPED, outcomes[2].outcome)
        assertTrue(outcomes[2].asrMisunderstood)
        assertEquals("deploy docker build", outcomes[2].userFinalText)

        assertEquals(TrainingSchema.OUTCOME_DELETED_AND_REDICTATED, outcomes[3].outcome)
        assertTrue(outcomes[3].asrMisunderstood)
        assertEquals("u_5", outcomes[3].retryUtteranceId)
        assertEquals("check Jellyfin server", outcomes[3].userFinalText)

        assertEquals(TrainingSchema.OUTCOME_VOICE_COMMAND_UNDONE, outcomes[4].outcome)
        assertTrue(outcomes[4].asrMisunderstood)
        assertEquals("check Jellyfin new line", outcomes[4].userFinalText)

        assertEquals(TrainingSchema.OUTCOME_EMPTY_OR_NO_SPEECH, outcomes[5].outcome)
        assertTrue(outcomes[5].asrMisunderstood)
    }

    @Test
    fun `token confidence softmax and aggregator accurately track avg min and low conf tokens`() {
        // Peaked logit with large offset verifies overflow-safe log-sum-exp stability
        val peaked = OnnxTranscriptionEngine.argmaxAndProb(floatArrayOf(100f, 105f, 100f))
        assertEquals(1, peaked.tokenId)
        assertTrue("Expected high prob > 0.98, got ${peaked.prob}", peaked.prob > 0.98f)

        // Uniform 4-way logits -> exact 0.25 probability
        val uniform = OnnxTranscriptionEngine.argmaxAndProb(floatArrayOf(2f, 2f, 2f, 2f))
        assertEquals(0.25f, uniform.prob, 1e-4f)

        val agg = TokenConfidenceAggregator(lowConfThreshold = 0.65f)
        agg.record(10, "open", 0.96f)
        agg.record(11, "tail", 0.42f)
        agg.record(12, "scale", 0.58f)
        agg.record(13, "now", 0.92f)

        val summary = agg.summarize()
        assertEquals(0.72f, summary.avgTokenProb, 1e-3f)
        assertEquals(0.42f, summary.minTokenProb, 1e-3f)
        assertEquals(2, summary.lowConfTokens.size)
        assertEquals("tail", summary.lowConfTokens[0].text)
        assertEquals("scale", summary.lowConfTokens[1].text)
    }
}
