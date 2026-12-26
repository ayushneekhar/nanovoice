package com.nanovoice.app.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.sqrt

/** Main-thread start/stop. The capture thread owns reads and releases its own native handle. */
class AudioRecorder {
    interface VadCallbacks {
        fun onRmsDb(rmsDb: Float)
        fun onSpeechStart()
    }

    enum class End { SILENCE, NO_SPEECH, LIMIT, AUDIO_ERROR }

    private val main = Handler(Looper.getMainLooper())
    private val _isRecording = MutableStateFlow(false)
    val isRecording = _isRecording.asStateFlow()
    private val _amplitude = MutableStateFlow(0f)
    val amplitude = _amplitude.asStateFlow()
    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs = _elapsedMs.asStateFlow()

    private class Capture(val recorder: AudioRecord, retainAudio: Boolean) {
        var samples = if (retainAudio) FloatArray(SAMPLE_RATE * 2) else null
        var count = 0
        @Volatile var stopped = false
    }

    private var current: Capture? = null

    /** [onFrame] borrows the frame for the duration of the call. [onEnd] must stop or cancel. */
    fun start(
        vadCallbacks: VadCallbacks? = null,
        vadSilenceTimeoutMs: Long = 1800L,
        vadNoSpeechTimeoutMs: Long = 6000L,
        onFrame: ((FloatArray, Float) -> Unit)? = null,
        retainAudio: Boolean = true,
        onEnd: (End) -> Unit
    ): Boolean {
        if (current != null) return false
        val recorder = openRecorder() ?: return false
        val capture = Capture(recorder, retainAudio)
        current = capture
        _amplitude.value = 0f
        _elapsedMs.value = 0L
        _isRecording.value = true
        Thread({
            val end = try {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                readLoop(capture, vadCallbacks, vadSilenceTimeoutMs, vadNoSpeechTimeoutMs, onFrame)
            } catch (e: Exception) {
                if (!capture.stopped) Log.w(TAG, "Capture interrupted", e)
                End.AUDIO_ERROR
            } finally {
                synchronized(recorder) { runCatching { recorder.release() } }
            }
            if (!capture.stopped) main.post {
                if (current === capture) onEnd(end)
            }
        }, "NanoVoice-AudioCapture").start()
        return true
    }

    @SuppressLint("MissingPermission")
    private fun openRecorder(): AudioRecord? {
        val minimum = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minimum <= 0) return null
        // Keep scheduling headroom in the native FIFO. Read only one 20 ms frame at a time.
        val frameBytes = CHUNK_SAMPLES * Short.SIZE_BYTES
        val bytes = maxOf(4, (minimum * 2 + frameBytes - 1) / frameBytes) * frameBytes
        // Leave routing to Android, including headset handoffs. Some routes initialize the
        // recognition source successfully but refuse to start it.
        for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            var candidate: AudioRecord? = null
            try {
                candidate = AudioRecord(
                    source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bytes
                )
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    candidate.startRecording()
                    if (candidate.recordingState == AudioRecord.RECORDSTATE_RECORDING) return candidate
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not start source $source", e)
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    private fun readLoop(
        capture: Capture,
        vad: VadCallbacks?,
        silenceMs: Long,
        noSpeechMs: Long,
        onFrame: ((FloatArray, Float) -> Unit)?
    ): End {
        val pcm = ShortArray(CHUNK_SAMPLES)
        val frame = FloatArray(CHUNK_SAMPLES)
        val meter = VoiceAmplitudeMapper.AdaptiveTracker()
        val endpoint = SpeechEndpoint(silenceMs, noSpeechMs)
        var emptyReads = 0
        var zeroSamples = 0
        var nextMeterSample = 0
        while (!capture.stopped) {
            val read = capture.recorder.read(pcm, 0, minOf(pcm.size, MAX_SAMPLES - capture.count))
            // Includes ERROR_DEAD_OBJECT after an audio route/server change. Never spin on errors.
            if (read < 0) return End.AUDIO_ERROR
            if (read == 0) {
                if (++emptyReads >= 20) return End.AUDIO_ERROR
                Thread.sleep(10)
                continue
            }
            emptyReads = 0
            var energy = 0.0
            for (i in 0 until read) {
                val sample = pcm[i] / 32768f
                frame[i] = sample
                energy += sample * sample
            }
            // Android can keep returning valid, entirely muted buffers when another
            // client owns the mic. Query the route only after a full second of zeros.
            zeroSamples = if (energy == 0.0) zeroSamples + read else 0
            if (zeroSamples >= SAMPLE_RATE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                zeroSamples = 0
                if (capture.recorder.activeRecordingConfiguration?.isClientSilenced == true) {
                    return End.AUDIO_ERROR
                }
            }
            val rms = sqrt(energy / read).toFloat()
            // Stop fences the last frame and detaches the buffer without joining a blocking read.
            synchronized(capture) {
                if (capture.stopped) return End.AUDIO_ERROR
                val total = capture.count + read
                capture.samples?.let { samples ->
                    val dest = if (total <= samples.size) samples else {
                        samples.copyOf(minOf(MAX_SAMPLES, samples.size * 2)).also { capture.samples = it }
                    }
                    frame.copyInto(dest, capture.count, 0, read)
                }
                capture.count = total
                onFrame?.invoke(if (read == frame.size) frame else frame.copyOf(read), rms)
                val elapsed = total * 1000L / SAMPLE_RATE
                val level = meter.processRms(rms)
                if (total >= nextMeterSample) {
                    nextMeterSample = total + SAMPLE_RATE / 25
                    _amplitude.value = level
                    vad?.onRmsDb(VoiceAmplitudeMapper.rmsToDb(rms).coerceAtLeast(-60f))
                }
                if (elapsed - _elapsedMs.value >= 1000L) _elapsedMs.value = elapsed / 1000L * 1000L
                if (vad != null) {
                    when (endpoint.accept(rms, read)) {
                        SpeechEndpoint.Event.START -> vad.onSpeechStart()
                        SpeechEndpoint.Event.END -> return End.SILENCE
                        SpeechEndpoint.Event.TIMEOUT -> return End.NO_SPEECH
                        SpeechEndpoint.Event.NONE -> Unit
                    }
                }
                if (total >= MAX_SAMPLES) return End.LIMIT
            }
        }
        return End.AUDIO_ERROR
    }

    private fun detach(): Capture? {
        val capture = current ?: return null
        current = null
        synchronized(capture) { capture.stopped = true }
        synchronized(capture.recorder) { runCatching { capture.recorder.stop() } }
        _isRecording.value = false
        _amplitude.value = 0f
        return capture
    }

    fun stop(): FloatArray {
        val capture = detach() ?: return FloatArray(0)
        return capture.samples?.copyOf(capture.count) ?: FloatArray(0)
    }

    fun cancel() {
        detach()
        _elapsedMs.value = 0L
    }

    companion object {
        const val SAMPLE_RATE = 16000
        private const val TAG = "NanoVoice-Audio"
        private const val CHUNK_SAMPLES = SAMPLE_RATE / 50
        private const val MAX_SAMPLES = SAMPLE_RATE * 300
    }
}
