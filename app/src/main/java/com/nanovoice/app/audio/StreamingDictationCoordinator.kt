package com.nanovoice.app.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates on-the-fly streaming transcription without letting inference passes pile up:
 *
 * - Incoming [StreamSegmentAction.RunPartial] requests overwrite any unstarted pending partial
 *   (coalescing), so the single-threaded ONNX engine always works on the freshest audio.
 * - Incoming [StreamSegmentAction.CommitSegment] requests are queued in order so no finalized
 *   clause/sentence is ever dropped, and immediately invalidate stale partials from that segment.
 * - [stopAndFinish] flushes any remaining active utterance audio, drains pending commits, and
 *   invokes [onFinished].
 * - [cancel] discards all queued passes and ignores any in-flight partial result.
 */
class StreamingDictationCoordinator(
    private val scope: CoroutineScope,
    private val segmenter: StreamingVoiceSegmenter = StreamingVoiceSegmenter(),
    private val transcribeFn: suspend (FloatArray) -> String,
    private val onPartialText: (segmentId: Int, text: String) -> Unit,
    private val onCommitText: (segmentId: Int, text: String) -> Unit,
    private val onError: (Throwable) -> Unit = {},
    private val onFinished: () -> Unit = {},
    private val onCommitSegment: ((segmentId: Int, samples: FloatArray, text: String) -> Unit)? = null
) {
    private val active = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)

    // Latest unstarted partial (overwritten by newer partials so inference never queues up)
    private val pendingPartial = AtomicReference<StreamSegmentAction.RunPartial?>(null)

    // Ordered queue of finalized segments waiting to be transcribed & committed
    private val commitQueue = ConcurrentLinkedQueue<StreamSegmentAction.CommitSegment>()

    // Highest segmentId that has already been scheduled for commit (stale partials <= this are dropped)
    private val committedUpToSegmentId = AtomicInteger(0)

    // Conflated wakeup signal for the single background inference worker
    private var signalChannel: Channel<Unit> = Channel(Channel.CONFLATED)
    private var workerJob: Job? = null

    fun start() {
        segmenter.reset()
        pendingPartial.set(null)
        commitQueue.clear()
        committedUpToSegmentId.set(0)
        cancelled.set(false)
        stopping.set(false)
        active.set(true)

        signalChannel.close()
        signalChannel = Channel(Channel.CONFLATED)
        workerJob?.cancel()
        workerJob = scope.launch {
            runWorkerLoop()
        }
    }

    /** Called from the AudioRecord capture thread with each 20ms normalized PCM frame. */
    fun onAudioFrame(frame: FloatArray) {
        if (!active.get() || cancelled.get() || stopping.get()) return
        when (val action = segmenter.onFrame(frame)) {
            is StreamSegmentAction.None -> Unit
            is StreamSegmentAction.RunPartial -> {
                if (action.segmentId > committedUpToSegmentId.get()) {
                    pendingPartial.set(action)
                    signalChannel.trySend(Unit)
                }
            }
            is StreamSegmentAction.CommitSegment -> {
                committedUpToSegmentId.set(maxOf(committedUpToSegmentId.get(), action.segmentId))
                // Drop any pending partial belonging to this now-finalized segment
                pendingPartial.updateAndGet { cur ->
                    if (cur != null && cur.segmentId <= action.segmentId) null else cur
                }
                commitQueue.add(action)
                signalChannel.trySend(Unit)
            }
        }
    }

    /** Called when user taps Stop: flushes remaining speech, runs final pass, and invokes [onFinished]. */
    fun stopAndFinish() {
        if (!active.get() || cancelled.get()) {
            onFinished()
            return
        }
        if (!stopping.compareAndSet(false, true)) return

        pendingPartial.set(null)
        val tail = segmenter.flushFinal()
        if (tail != null) {
            committedUpToSegmentId.set(maxOf(committedUpToSegmentId.get(), tail.segmentId))
            commitQueue.add(tail)
        }
        signalChannel.trySend(Unit)
    }

    fun cancel() {
        cancelled.set(true)
        active.set(false)
        stopping.set(false)
        pendingPartial.set(null)
        commitQueue.clear()
        signalChannel.close()
        workerJob?.cancel()
        workerJob = null
        segmenter.reset()
    }

    private suspend fun runWorkerLoop() {
        try {
            while (!cancelled.get()) {
                // 1. Always prioritize finalized segment commits over partials
                val commit = commitQueue.poll()
                if (commit != null) {
                    val text = runCatching { transcribeFn(commit.samples).trim() }
                        .onFailure { if (!cancelled.get()) onError(it) }
                        .getOrDefault("")
                    if (!cancelled.get()) {
                        onCommitSegment?.invoke(commit.segmentId, commit.samples, text)
                        onCommitText(commit.segmentId, text)
                    }
                    continue
                }

                // 2. If stopping and commitQueue is empty, we are completely done!
                if (stopping.get()) {
                    active.set(false)
                    if (!cancelled.get()) {
                        onFinished()
                    }
                    return
                }

                // 3. Otherwise process latest coalesced partial if any
                val partial = pendingPartial.getAndSet(null)
                if (partial != null) {
                    // Skip if this segment has already been finalized while waiting
                    if (partial.segmentId <= committedUpToSegmentId.get()) {
                        continue
                    }
                    val text = runCatching { transcribeFn(partial.samples).trim() }
                        .onFailure { if (!cancelled.get()) onError(it) }
                        .getOrDefault("")
                    // Only deliver partial if still active, not cancelled, and segment wasn't committed during inference
                    if (!cancelled.get() &&
                        !stopping.get() &&
                        partial.segmentId > committedUpToSegmentId.get() &&
                        text.isNotEmpty()
                    ) {
                        onPartialText(partial.segmentId, text)
                    }
                    continue
                }

                // 4. Wait for next frame action or stop signal
                val received = signalChannel.receiveCatching()
                if (received.isClosed) return
            }
        } finally {
            active.set(false)
        }
    }
}
