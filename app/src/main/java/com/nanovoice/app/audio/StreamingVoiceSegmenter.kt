package com.nanovoice.app.audio

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Actions emitted by [StreamingVoiceSegmenter] as 16 kHz mono float32 frames arrive.
 */
sealed class StreamSegmentAction {
    data object None : StreamSegmentAction()

    /**
     * Trigger an incremental live transcription pass on the active utterance.
     * Callers should coalesce/drop older pending partials so inference never piles up.
     */
    data class RunPartial(
        val samples: FloatArray,
        val segmentId: Int,
        val generation: Int
    ) : StreamSegmentAction()

    /**
     * Commit a finalized sentence/clause segment (after ~1.0s silence pause, safety max-duration split,
     * or user tapping Stop) and reset the live composing text for the next utterance.
     */
    data class CommitSegment(
        val samples: FloatArray,
        val segmentId: Int
    ) : StreamSegmentAction()
}

/**
 * Pure-Kotlin VAD & incremental utterance segmenter for on-the-fly streaming dictation
 * with Cohere Transcribe 2 Nano.
 *
 * Behavior:
 * - Buffers a tiny 200ms pre-roll before speech starts so leading consonants are never clipped.
 * - While actively speaking, emits [StreamSegmentAction.RunPartial] every ~1.3s of new speech.
 * - Upon a brief ~520ms VAD pause with un-transcribed speech, emits an immediate [StreamSegmentAction.RunPartial].
 * - Upon a clear ~1.0s clause/sentence pause, emits [StreamSegmentAction.CommitSegment] and resets
 *   the active segment buffer so long dictations keep constant low latency.
 * - If continuous speech exceeds [maxSegmentMs] (18s) without a pause, splits cleanly at the
 *   lowest-energy valley in the final 2.5s and carries the tail into the next segment.
 */
class StreamingVoiceSegmenter(
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    private val speechRmsThreshold: Float = DEFAULT_SPEECH_RMS_THRESHOLD,
    private val minPartialSpeechMs: Long = 550L,
    private val partialIntervalMs: Long = 1300L,
    private val briefPauseMs: Long = 520L,
    private val minNewSpeechForBriefPauseMs: Long = 220L,
    private val commitPauseMs: Long = 1000L,
    private val minCommitSpeechMs: Long = 200L,
    private val preRollMs: Long = 200L,
    private val maxSegmentMs: Long = 18_000L
) {
    private val preRollCapacity = ((preRollMs * sampleRate) / 1000L).toInt().coerceAtLeast(320)
    private val minPartialSamples = ((minPartialSpeechMs * sampleRate) / 1000L).toInt()
    private val partialIntervalSamples = ((partialIntervalMs * sampleRate) / 1000L).toInt()
    private val briefPauseSamples = ((briefPauseMs * sampleRate) / 1000L).toInt()
    private val minNewSpeechBriefSamples = ((minNewSpeechForBriefPauseMs * sampleRate) / 1000L).toInt()
    private val commitPauseSamples = ((commitPauseMs * sampleRate) / 1000L).toInt()
    private val minCommitSpeechSamples = ((minCommitSpeechMs * sampleRate) / 1000L).toInt()
    private val maxSegmentSamples = ((maxSegmentMs * sampleRate) / 1000L).toInt()

    private val lock = Any()

    // Rolling ring buffer used before speech starts in the current segment
    private var preRollBuf = FloatArray(preRollCapacity)
    private var preRollWrite = 0
    private var preRollCount = 0

    // Active utterance segment buffer
    private var segmentBuf = FloatArray(sampleRate * 4)
    private var segmentSize = 0

    private var currentSegmentId = 1
    private var partialGeneration = 0
    private var speechDetected = false
    private var speechSamplesInSegment = 0
    private var speechSamplesSinceLastPartial = 0
    private var trailingSilenceSamples = 0
    private var briefPausePartialFired = false

    fun reset() {
        synchronized(lock) {
            preRollWrite = 0
            preRollCount = 0
            segmentSize = 0
            currentSegmentId = 1
            partialGeneration = 0
            speechDetected = false
            speechSamplesInSegment = 0
            speechSamplesSinceLastPartial = 0
            trailingSilenceSamples = 0
            briefPausePartialFired = false
        }
    }

    fun activeSegmentId(): Int = synchronized(lock) { currentSegmentId }

    fun onFrame(frame: FloatArray): StreamSegmentAction {
        if (frame.isEmpty()) return StreamSegmentAction.None
        val rms = computeRms(frame)

        synchronized(lock) {
            val isSpeech = rms >= speechRmsThreshold

            if (isSpeech) {
                if (!speechDetected) {
                    // Flush pre-roll into the newly started segment
                    flushPreRollLocked()
                    speechDetected = true
                }
                appendToSegmentLocked(frame)
                speechSamplesInSegment += frame.size
                speechSamplesSinceLastPartial += frame.size
                trailingSilenceSamples = 0
                briefPausePartialFired = false

                // Safety split for long uninterrupted monologues (> maxSegmentMs)
                if (segmentSize >= maxSegmentSamples) {
                    return splitLongSegmentLocked()
                }

                // Periodic incremental partial pass (~1.3s of new speech)
                if (speechSamplesInSegment >= minPartialSamples &&
                    speechSamplesSinceLastPartial >= partialIntervalSamples
                ) {
                    speechSamplesSinceLastPartial = 0
                    partialGeneration++
                    return StreamSegmentAction.RunPartial(
                        samples = segmentBuf.copyOf(segmentSize),
                        segmentId = currentSegmentId,
                        generation = partialGeneration
                    )
                }
                return StreamSegmentAction.None
            } else {
                if (!speechDetected) {
                    appendToPreRollLocked(frame)
                    return StreamSegmentAction.None
                }

                // We have speech in the current segment and now observe silence
                appendToSegmentLocked(frame)
                trailingSilenceSamples += frame.size

                // Clear sentence/clause pause (~1.0s) -> commit and reset buffer!
                if (trailingSilenceSamples >= commitPauseSamples) {
                    if (speechSamplesInSegment >= minCommitSpeechSamples) {
                        val out = segmentBuf.copyOf(segmentSize)
                        val committedId = currentSegmentId
                        clearActiveSegmentLocked(advanceId = true)
                        return StreamSegmentAction.CommitSegment(out, committedId)
                    } else {
                        // Ignore tiny transient pop/click
                        clearActiveSegmentLocked(advanceId = false)
                        return StreamSegmentAction.None
                    }
                }

                // Brief VAD pause (~520ms) -> quick partial update if new speech hasn't been inferred yet
                if (!briefPausePartialFired &&
                    trailingSilenceSamples >= briefPauseSamples &&
                    speechSamplesInSegment >= minPartialSamples &&
                    speechSamplesSinceLastPartial >= minNewSpeechBriefSamples
                ) {
                    briefPausePartialFired = true
                    speechSamplesSinceLastPartial = 0
                    partialGeneration++
                    return StreamSegmentAction.RunPartial(
                        samples = segmentBuf.copyOf(segmentSize),
                        segmentId = currentSegmentId,
                        generation = partialGeneration
                    )
                }

                return StreamSegmentAction.None
            }
        }
    }

    /**
     * Called when the user taps Stop: flushes any remaining active utterance audio as a final commit.
     */
    fun flushFinal(): StreamSegmentAction.CommitSegment? {
        synchronized(lock) {
            if (!speechDetected || speechSamplesInSegment < minCommitSpeechSamples || segmentSize == 0) {
                clearActiveSegmentLocked(advanceId = false)
                return null
            }
            val out = segmentBuf.copyOf(segmentSize)
            val id = currentSegmentId
            clearActiveSegmentLocked(advanceId = true)
            return StreamSegmentAction.CommitSegment(out, id)
        }
    }

    private fun splitLongSegmentLocked(): StreamSegmentAction.CommitSegment {
        val searchWindow = min(segmentSize / 3, (sampleRate * 2.5f).toInt())
        val searchStart = max(0, segmentSize - searchWindow)
        val energyWin = 1600 // 100ms
        var bestSplit = segmentSize - (sampleRate / 2)
        var bestEnergy = Double.POSITIVE_INFINITY

        var pos = searchStart
        while (pos + energyWin <= segmentSize) {
            var sumSq = 0.0
            for (i in pos until pos + energyWin) {
                val s = segmentBuf[i].toDouble()
                sumSq += s * s
            }
            if (sumSq < bestEnergy) {
                bestEnergy = sumSq
                bestSplit = pos + energyWin / 2
            }
            pos += energyWin / 2
        }

        val head = segmentBuf.copyOf(bestSplit)
        val tailLen = segmentSize - bestSplit
        val committedId = currentSegmentId

        // Carry tail forward into next segment so no mid-word audio is dropped
        if (tailLen > 0) {
            System.arraycopy(segmentBuf, bestSplit, segmentBuf, 0, tailLen)
            segmentSize = tailLen
            currentSegmentId++
            speechDetected = true
            speechSamplesInSegment = tailLen
            speechSamplesSinceLastPartial = tailLen
            trailingSilenceSamples = 0
            briefPausePartialFired = false
        } else {
            clearActiveSegmentLocked(advanceId = true)
        }
        return StreamSegmentAction.CommitSegment(head, committedId)
    }

    private fun appendToPreRollLocked(frame: FloatArray) {
        for (s in frame) {
            preRollBuf[preRollWrite] = s
            preRollWrite = (preRollWrite + 1) % preRollCapacity
            if (preRollCount < preRollCapacity) preRollCount++
        }
    }

    private fun flushPreRollLocked() {
        if (preRollCount == 0) return
        ensureSegmentCapacityLocked(segmentSize + preRollCount)
        val startIdx = (preRollWrite - preRollCount + preRollCapacity) % preRollCapacity
        val firstPart = min(preRollCount, preRollCapacity - startIdx)
        System.arraycopy(preRollBuf, startIdx, segmentBuf, segmentSize, firstPart)
        segmentSize += firstPart
        val remaining = preRollCount - firstPart
        if (remaining > 0) {
            System.arraycopy(preRollBuf, 0, segmentBuf, segmentSize, remaining)
            segmentSize += remaining
        }
        preRollWrite = 0
        preRollCount = 0
    }

    private fun appendToSegmentLocked(frame: FloatArray) {
        ensureSegmentCapacityLocked(segmentSize + frame.size)
        System.arraycopy(frame, 0, segmentBuf, segmentSize, frame.size)
        segmentSize += frame.size
    }

    private fun ensureSegmentCapacityLocked(required: Int) {
        if (required <= segmentBuf.size) return
        var newCap = segmentBuf.size
        while (newCap < required) {
            newCap *= 2
        }
        segmentBuf = segmentBuf.copyOf(newCap)
    }

    private fun clearActiveSegmentLocked(advanceId: Boolean) {
        segmentSize = 0
        preRollWrite = 0
        preRollCount = 0
        speechDetected = false
        speechSamplesInSegment = 0
        speechSamplesSinceLastPartial = 0
        trailingSilenceSamples = 0
        briefPausePartialFired = false
        if (advanceId) {
            currentSegmentId++
        }
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE = 16000
        const val DEFAULT_SPEECH_RMS_THRESHOLD = 0.012f

        fun computeRms(samples: FloatArray): Float {
            if (samples.isEmpty()) return 0f
            var sumSq = 0.0
            for (s in samples) {
                sumSq += s.toDouble() * s.toDouble()
            }
            return sqrt(sumSq / samples.size).toFloat()
        }
    }
}
