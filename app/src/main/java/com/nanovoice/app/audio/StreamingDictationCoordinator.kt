package com.nanovoice.app.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

/**
 * One worker per dictation turn. The capture thread only queues immutable snapshots.
 * Final segments are ordered, previews are replaceable, and Stop publishes the tail
 * and the end of the stream in one critical section.
 *
 * [isLive] is the user's "Live transcription" toggle. A turn started with it off never previews
 * or segments: the whole recording is transcribed once, on Stop. Turning it off mid-turn holds
 * back everything not yet shown until Stop.
 */
class StreamingDictationCoordinator<T : Any>(
    private val scope: CoroutineScope,
    private val segmenter: StreamingVoiceSegmenter = StreamingVoiceSegmenter(),
    private val transcribeFn: suspend (FloatArray) -> T,
    private val onPartial: (T) -> Unit,
    private val onCommit: (FloatArray, T) -> Unit,
    private val onError: (Exception) -> Unit,
    private val onFinished: () -> Unit,
    private val onPartialError: (Exception) -> Unit = onError,
    private val isLive: () -> Boolean = { true }
) {
    private val lock = Any()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val commits = ArrayDeque<StreamSegmentAction.CommitSegment>()
    private var pending: StreamSegmentAction.RunPartial? = null
    private var running: Pair<FloatArray, Job>? = null
    private var stopping = false
    private var segmenting = false
    private var hasSegments = false
    private var worker: Job? = null

    fun start() {
        check(worker == null)
        segmenting = isLive()
        worker = scope.launch { runWorker() }
    }

    fun onAudioFrame(frame: FloatArray, rms: Float = StreamingVoiceSegmenter.computeRms(frame)) {
        synchronized(lock) {
            if (stopping || !segmenting) return
            when (val action = segmenter.onFrame(frame, rms)) {
                StreamSegmentAction.None -> return
                is StreamSegmentAction.RunPartial -> pending = action
                is StreamSegmentAction.CommitSegment -> enqueue(action)
            }
        }
        signal.trySend(Unit)
    }

    private fun enqueue(action: StreamSegmentAction.CommitSegment) {
        pending = null
        hasSegments = true
        commits.addLast(action)
        running?.let { (audio, job) -> if (audio !== action.samples) job.cancel() }
    }

    /**
     * [recording] is the full audio of the turn. It is the only input of a non-live turn, and the
     * fallback of a live turn whose speech was too quiet or sparse for the segmenter to keep.
     */
    fun stopAndFinish(recording: FloatArray = FloatArray(0)) {
        synchronized(lock) {
            if (stopping) return
            stopping = true
            pending = null
            if (segmenting) segmenter.flushFinal()?.let(::enqueue)
            if (!hasSegments && recording.isNotEmpty()) {
                enqueue(StreamSegmentAction.CommitSegment(recording, segmenter.activeSegmentId()))
            }
        }
        signal.trySend(Unit)
    }

    fun cancel() {
        synchronized(lock) {
            stopping = true
            pending = null
            commits.clear()
        }
        worker?.cancel()
        signal.close()
    }

    private suspend fun runWorker() {
        // A brief pause and the following commit can share exactly the same padded PCM.
        var preview: Pair<FloatArray, T>? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            val next = synchronized(lock) {
                if (!stopping && !isLive()) {
                    pending = null
                    StreamSegmentAction.None
                } else {
                    commits.removeFirstOrNull() ?: pending?.also { pending = null }
                        ?: if (stopping) null else StreamSegmentAction.None
                }
            }
            when (next) {
                null -> {
                    onFinished()
                    return
                }
                StreamSegmentAction.None -> if (signal.receiveCatching().isClosed) return
                is StreamSegmentAction.CommitSegment -> {
                    try {
                        val result = preview?.takeIf { it.first === next.samples }?.second
                            ?: transcribeFn(next.samples)
                        currentCoroutineContext().ensureActive()
                        onCommit(next.samples, result)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onError(e)
                    }
                    preview = null
                }
                is StreamSegmentAction.RunPartial -> supervisorScope {
                    val task = async(start = CoroutineStart.LAZY) { transcribeFn(next.samples) }
                    synchronized(lock) {
                        if (stopping || commits.isNotEmpty() || pending != null) {
                            task.cancel()
                            return@supervisorScope
                        }
                        running = next.samples to task
                    }
                    try {
                        val result = task.await()
                        preview = next.samples to result
                        if (isLive() && synchronized(lock) { !stopping && commits.isEmpty() && pending == null }) {
                            onPartial(result)
                        }
                    } catch (_: CancellationException) {
                        currentCoroutineContext().ensureActive() // Superseded preview, or whole turn cancelled?
                    } catch (e: Exception) {
                        onPartialError(e)
                    } finally {
                        synchronized(lock) { running = null }
                    }
                }
            }
        }
    }
}
