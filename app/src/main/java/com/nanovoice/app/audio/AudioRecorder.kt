package com.nanovoice.app.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Lightweight 16 kHz mono PCM16 AudioRecord wrapper with live RMS amplitude meter
 * and optional end-of-speech silence callback (used by RecognitionService).
 */
class AudioRecorder {

    interface VadCallbacks {
        fun onRmsDb(rmsDb: Float)
        fun onSpeechStart()
        fun onAutoSilenceTimeout()
    }

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    /** Normalized visual amplitude in [0f, 1f] for waveform meters. */
    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()

    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()

    private val lock = Any()
    @Volatile
    private var recordingFlag = false
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private var buffer = FloatArray(INITIAL_CAPACITY)
    private var sampleCount = 0

    @SuppressLint("MissingPermission")
    fun start(
        vadCallbacks: VadCallbacks? = null,
        vadSilenceTimeoutMs: Long = 1800L,
        vadNoSpeechTimeoutMs: Long = 6000L,
        vadSpeechThreshold: Float = 0.015f,
        onFrame: ((FloatArray) -> Unit)? = null
    ): Boolean {
        synchronized(lock) {
            if (recordingFlag) return true

            val minBufBytes = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufBytes == AudioRecord.ERROR || minBufBytes == AudioRecord.ERROR_BAD_VALUE) {
                return false
            }

            val bufferBytes = max(minBufBytes * 2, CHUNK_SAMPLES * 2 * 4)
            val recorder = createBestAudioRecord(bufferBytes) ?: return false

            buffer = FloatArray(INITIAL_CAPACITY)
            sampleCount = 0
            audioRecord = recorder
            recordingFlag = true
            _isRecording.value = true
            _amplitude.value = 0f
            _elapsedMs.value = 0L

            try {
                recorder.startRecording()
            } catch (e: Exception) {
                recorder.release()
                audioRecord = null
                recordingFlag = false
                _isRecording.value = false
                return false
            }

            val thread = Thread({
                readLoop(
                    recorder = recorder,
                    vadCallbacks = vadCallbacks,
                    vadSilenceTimeoutMs = vadSilenceTimeoutMs,
                    vadNoSpeechTimeoutMs = vadNoSpeechTimeoutMs,
                    vadSpeechThreshold = vadSpeechThreshold,
                    onFrame = onFrame
                )
            }, "NanoVoice-AudioCapture")
            thread.priority = Thread.MAX_PRIORITY
            captureThread = thread
            thread.start()
            return true
        }
    }

    @SuppressLint("MissingPermission")
    private fun createBestAudioRecord(bufferBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            try {
                val rec = AudioRecord(
                    source,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    return rec
                }
                rec.release()
            } catch (_: Exception) {
                // Try fallback source
            }
        }
        return null
    }

    private fun readLoop(
        recorder: AudioRecord,
        vadCallbacks: VadCallbacks?,
        vadSilenceTimeoutMs: Long,
        vadNoSpeechTimeoutMs: Long,
        vadSpeechThreshold: Float,
        onFrame: ((FloatArray) -> Unit)?
    ) {
        val pcmChunk = ShortArray(CHUNK_SAMPLES)
        val startTimeMs = System.currentTimeMillis()
        var smoothedAmp = 0f
        var speechDetected = false
        var lastSpeechMs = startTimeMs
        var autoStopped = false

        try {
            while (recordingFlag) {
                val read = recorder.read(pcmChunk, 0, pcmChunk.size)
                if (read <= 0) {
                    if (read == AudioRecord.ERROR_INVALID_OPERATION || read == AudioRecord.ERROR_BAD_VALUE) {
                        break
                    }
                    continue
                }

                var sumSq = 0.0
                val frameOut = if (onFrame != null) FloatArray(read) else null
                synchronized(lock) {
                    val remainingCap = MAX_SAMPLES - sampleCount
                    val toCopy = min(read, remainingCap)
                    if (toCopy > 0) {
                        ensureCapacity(sampleCount + toCopy)
                        for (i in 0 until toCopy) {
                            val normalized = pcmChunk[i] / 32768.0f
                            buffer[sampleCount + i] = normalized
                            if (frameOut != null) frameOut[i] = normalized
                            sumSq += normalized * normalized
                        }
                        sampleCount += toCopy
                    }
                    if (frameOut != null && toCopy < read) {
                        for (i in toCopy until read) {
                            val normalized = pcmChunk[i] / 32768.0f
                            frameOut[i] = normalized
                            sumSq += normalized * normalized
                        }
                    }
                    if (sampleCount >= MAX_SAMPLES) {
                        recordingFlag = false
                    }
                }

                if (onFrame != null && frameOut != null) {
                    try {
                        onFrame.invoke(frameOut)
                    } catch (_: Exception) {
                    }
                }

                val rms = if (read > 0) sqrt(sumSq / read).toFloat() else 0f
                // Perceptual dBFS scaling with fast attack & smooth decay for Hex-style visualizer
                val visual = VoiceAmplitudeMapper.rmsToVisualAmplitude(rms)
                smoothedAmp = VoiceAmplitudeMapper.smooth(smoothedAmp, visual)
                _amplitude.value = smoothedAmp

                val nowMs = System.currentTimeMillis()
                _elapsedMs.value = nowMs - startTimeMs

                if (vadCallbacks != null && !autoStopped) {
                    val rmsDb = if (rms > 1e-6f) (20.0 * log10(rms.toDouble())).toFloat() else -60f
                    vadCallbacks.onRmsDb(rmsDb)
                    if (rms >= vadSpeechThreshold) {
                        if (!speechDetected) {
                            speechDetected = true
                            vadCallbacks.onSpeechStart()
                        }
                        lastSpeechMs = nowMs
                    } else {
                        val silenceElapsed = nowMs - lastSpeechMs
                        if (speechDetected && silenceElapsed >= vadSilenceTimeoutMs) {
                            autoStopped = true
                            vadCallbacks.onAutoSilenceTimeout()
                        } else if (!speechDetected && (nowMs - startTimeMs) >= vadNoSpeechTimeoutMs) {
                            autoStopped = true
                            vadCallbacks.onAutoSilenceTimeout()
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Recorder stopped or interrupted
        }
    }

    private fun ensureCapacity(required: Int) {
        if (required <= buffer.size) return
        var newCap = buffer.size
        while (newCap < required) {
            newCap = min(MAX_SAMPLES, newCap * 2)
        }
        buffer = buffer.copyOf(newCap)
    }

    fun stop(): FloatArray {
        val thread: Thread?
        val recorder: AudioRecord?
        synchronized(lock) {
            recordingFlag = false
            thread = captureThread
            recorder = audioRecord
            captureThread = null
            audioRecord = null
        }

        try {
            recorder?.stop()
        } catch (_: Exception) {
        }
        try {
            thread?.join(600)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        try {
            recorder?.release()
        } catch (_: Exception) {
        }

        val result = synchronized(lock) {
            val out = buffer.copyOf(sampleCount)
            buffer = FloatArray(0)
            sampleCount = 0
            out
        }
        _isRecording.value = false
        _amplitude.value = 0f
        return result
    }

    fun cancel() {
        stop()
        _elapsedMs.value = 0L
    }

    companion object {
        const val SAMPLE_RATE = 16000
        private const val CHUNK_SAMPLES = 320 // 20 ms frames for smooth UI/VAD updates
        private const val INITIAL_CAPACITY = SAMPLE_RATE * 10 // 10 s initial buffer
        private const val MAX_SAMPLES = SAMPLE_RATE * 300 // 5 min safety cap (~19 MB)
    }
}
