package com.nanovoice.app.training

import com.google.gson.annotations.SerializedName

/**
 * Schema constants and JSONL data models for NanoVoice's ML fine-tuning training data logger.
 * Every field carries an explicit [@SerializedName] so release R8/ProGuard builds always emit
 * identical, stable JSONL keys.
 */
object TrainingSchema {
    const val SCHEMA_VERSION = 1

    // Stream A event types
    const val EVENT_CLEAN_WORD = "clean_word"
    const val EVENT_TYPO_SELF_CORRECTED = "typo_self_corrected"
    const val EVENT_AUTOCORRECT_ACCEPTED = "autocorrect_accepted"
    const val EVENT_AUTOCORRECT_REVERTED = "autocorrect_reverted"
    const val EVENT_SUGGESTION_SELECTED = "suggestion_selected"
    const val EVENT_SWIPE_ACCEPTED = "swipe_accepted"
    const val EVENT_SWIPE_CORRECTED = "swipe_corrected"

    // Stream A input methods
    const val INPUT_TAP = "tap"
    const val INPUT_SWIPE = "swipe"
    const val INPUT_SUGGESTION = "suggestion"
    const val INPUT_SNIPPET = "snippet"

    // Stream B outcomes
    const val OUTCOME_ACCEPTED_CLEAN = "accepted_clean"
    const val OUTCOME_PARTIAL_EDIT = "partial_edit"
    const val OUTCOME_DELETED_AND_RETYPED = "deleted_and_retyped"
    const val OUTCOME_DELETED_AND_REDICTATED = "deleted_and_redictated"
    const val OUTCOME_VOICE_COMMAND_UNDONE = "voice_command_undone"
    const val OUTCOME_EMPTY_OR_NO_SPEECH = "empty_or_no_speech"
}

data class CandidateScoreLog(
    @SerializedName("word") val word: String,
    @SerializedName("score") val score: Float
)

data class TapPointLog(
    @SerializedName("ch") val ch: String,
    @SerializedName("nx") val nx: Float,
    @SerializedName("ny") val ny: Float,
    @SerializedName("dx") val dx: Float,
    @SerializedName("dy") val dy: Float,
    @SerializedName("dt_ms") val dtMs: Long
)

data class SwipePointLog(
    @SerializedName("nx") val nx: Float,
    @SerializedName("ny") val ny: Float,
    @SerializedName("dt_ms") val dtMs: Long
)

data class TypingLogEvent(
    @SerializedName("schema_version") val schemaVersion: Int = TrainingSchema.SCHEMA_VERSION,
    @SerializedName("ts_ms") val tsMs: Long,
    @SerializedName("session_id") val sessionId: String,
    @SerializedName("app_pkg") val appPkg: String,
    @SerializedName("orientation") val orientation: String,
    @SerializedName("kb_w") val kbW: Int,
    @SerializedName("kb_h") val kbH: Int,
    @SerializedName("event_type") val eventType: String,
    @SerializedName("is_typo_or_correction") val isTypoOrCorrection: Boolean,
    @SerializedName("input_method") val inputMethod: String,
    @SerializedName("raw_typed") val rawTyped: String,
    @SerializedName("keystroke_trace") val keystrokeTrace: String,
    @SerializedName("committed_word") val committedWord: String,
    @SerializedName("final_word") val finalWord: String,
    @SerializedName("autocorrect_applied") val autocorrectApplied: Boolean,
    @SerializedName("autocorrect_reverted") val autocorrectReverted: Boolean,
    @SerializedName("candidates") val candidates: List<CandidateScoreLog> = emptyList(),
    @SerializedName("prev_words") val prevWords: List<String> = emptyList(),
    @SerializedName("tap_points") val tapPoints: List<TapPointLog> = emptyList(),
    @SerializedName("swipe_path") val swipePath: List<SwipePointLog> = emptyList()
)

data class LowConfTokenLog(
    @SerializedName("text") val text: String,
    @SerializedName("prob") val prob: Float
)

data class VoiceLogEvent(
    @SerializedName("schema_version") val schemaVersion: Int = TrainingSchema.SCHEMA_VERSION,
    @SerializedName("utterance_id") val utteranceId: String,
    @SerializedName("ts_ms") val tsMs: Long,
    @SerializedName("audio_file") val audioFile: String,
    @SerializedName("duration_ms") val durationMs: Long,
    @SerializedName("sample_rate") val sampleRate: Int = 16000,
    @SerializedName("rms_db") val rmsDb: Float,
    @SerializedName("peak_amp") val peakAmp: Float,
    @SerializedName("app_pkg") val appPkg: String,
    @SerializedName("model_id") val modelId: String,
    @SerializedName("language") val language: String,
    @SerializedName("transcript_mode") val transcriptMode: String,
    @SerializedName("raw_asr_text") val rawAsrText: String,
    @SerializedName("vocab_replaced_text") val vocabReplacedText: String,
    @SerializedName("final_inserted_text") val finalInsertedText: String,
    @SerializedName("voice_command_applied") val voiceCommandApplied: Boolean,
    @SerializedName("avg_token_prob") val avgTokenProb: Float,
    @SerializedName("min_token_prob") val minTokenProb: Float,
    @SerializedName("low_conf_tokens") val lowConfTokens: List<LowConfTokenLog> = emptyList()
)

data class WordDiffLog(
    @SerializedName("heard") val heard: String,
    @SerializedName("corrected") val corrected: String
)

data class VoiceOutcomeEvent(
    @SerializedName("schema_version") val schemaVersion: Int = TrainingSchema.SCHEMA_VERSION,
    @SerializedName("utterance_id") val utteranceId: String,
    @SerializedName("ts_ms") val tsMs: Long,
    @SerializedName("outcome") val outcome: String,
    @SerializedName("asr_misunderstood") val asrMisunderstood: Boolean,
    @SerializedName("user_final_text") val userFinalText: String,
    @SerializedName("word_diffs") val wordDiffs: List<WordDiffLog> = emptyList(),
    @SerializedName("retry_utterance_id") val retryUtteranceId: String? = null,
    @SerializedName("latency_to_outcome_ms") val latencyToOutcomeMs: Long = 0L
)

data class TrainingLogStats(
    val typingWordsLogged: Int = 0,
    val typoCorrectionPairs: Int = 0,
    val voiceClipsCount: Int = 0,
    val totalAudioDurationMs: Long = 0L,
    val voiceMisunderstandingsCount: Int = 0,
    val diskUsageBytes: Long = 0L
) {
    val diskUsageMb: Float
        get() = diskUsageBytes / (1024f * 1024f)
}
