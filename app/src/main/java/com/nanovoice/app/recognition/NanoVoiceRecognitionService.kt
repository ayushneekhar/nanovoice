package com.nanovoice.app.recognition

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.RemoteException
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.nanovoice.app.NanoVoiceApp
import com.nanovoice.app.audio.AudioRecorder
import com.nanovoice.app.audio.DictationAudioFocusManager
import com.nanovoice.app.audio.StreamingVoiceSegmenter
import com.nanovoice.app.audio.StreamSegmentAction
import com.nanovoice.app.data.LanguageOption
import com.nanovoice.app.data.ModelSpec
import com.nanovoice.app.training.LowConfTokenLog
import com.nanovoice.app.training.SensitiveFieldGuard
import com.nanovoice.app.training.TrainingSchema
import com.nanovoice.app.training.VoiceLogEvent
import com.nanovoice.app.training.VoiceOutcomeEvent
import com.nanovoice.app.training.WavAudioWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * System Android RecognitionService provider.
 * Allows third-party keyboards (HeliBoard, Gboard, Samsung Keyboard) and any app
 * using Android's SpeechRecognizer API to trigger on-device Cohere Transcribe 2 Nano.
 */
class NanoVoiceRecognitionService : RecognitionService() {

    private val app: NanoVoiceApp get() = application as NanoVoiceApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val recorder = AudioRecorder()
    private lateinit var audioFocusManager: DictationAudioFocusManager

    @Volatile
    private var activeCallback: Callback? = null
    private var requestedLanguage: LanguageOption? = null
    private var callingPackageHint: String = ""
    private var transcribeJob: Job? = null
    private var previewJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        audioFocusManager = DictationAudioFocusManager(this)
    }

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        if (listener == null) return

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            safeError(listener, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
            return
        }

        if (!app.transcriptionEngine.isModelAvailableOnDisk()) {
            safeError(listener, SpeechRecognizer.ERROR_CLIENT)
            return
        }

        if (activeCallback != null) {
            safeError(listener, SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
            return
        }

        activeCallback = listener
        callingPackageHint = recognizerIntent?.getStringExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE).orEmpty()
        val intentLang = recognizerIntent?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)
        requestedLanguage = if (!intentLang.isNullOrBlank()) {
            val mapped = LanguageOption.fromCode(intentLang)
            if (mapped == LanguageOption.AUTO) null else mapped
        } else {
            null
        }

        val silenceMs = recognizerIntent?.getLongExtra(
            RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
            DEFAULT_SILENCE_TIMEOUT_MS
        )?.coerceIn(800L, 6000L) ?: DEFAULT_SILENCE_TIMEOUT_MS

        val settings = app.settingsRepository.settings.value
        audioFocusManager.onDictationStart(settings.pauseMediaOnDictation)

        // Only generate previews for clients that request them. Bound speculative work to
        // the first segment. The final pass always sees the full unsegmented utterance.
        val previews = if (settings.liveStreamingDictation &&
            recognizerIntent?.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false) == true
        ) StreamingVoiceSegmenter(commitPauseMs = silenceMs + 100, partialIntervalMs = 1800L) else null

        val started = recorder.start(
            vadCallbacks = object : AudioRecorder.VadCallbacks {
                override fun onRmsDb(rmsDb: Float) {
                    scope.launch { notifyListening(listener) { rmsChanged(rmsDb) } }
                }

                override fun onSpeechStart() {
                    scope.launch { notifyListening(listener) { beginningOfSpeech() } }
                }
            },
            vadSilenceTimeoutMs = silenceMs,
            vadNoSpeechTimeoutMs = DEFAULT_NO_SPEECH_TIMEOUT_MS,
            onFrame = previews?.let { segmenter ->
                { frame, rms ->
                    if (segmenter.activeSegmentId() == 1) {
                        val action = segmenter.onFrame(frame, rms)
                        if (action is StreamSegmentAction.RunPartial) {
                            scope.launch { preview(listener, action.samples) }
                        }
                    }
                }
            },
            onEnd = { end ->
                if (activeCallback === listener) {
                    when (end) {
                        AudioRecorder.End.AUDIO_ERROR -> failListening(listener, SpeechRecognizer.ERROR_AUDIO)
                        AudioRecorder.End.NO_SPEECH -> failListening(listener, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                        else -> finishListeningAndTranscribe(listener)
                    }
                }
            }
        )

        if (!started) {
            audioFocusManager.onDictationEnd(endedNormally = false)
            activeCallback = null
            safeError(listener, SpeechRecognizer.ERROR_AUDIO)
            return
        }

        try {
            listener.readyForSpeech(Bundle())
        } catch (_: RemoteException) {
            recorder.cancel()
            audioFocusManager.onDictationEnd(endedNormally = false)
            activeCallback = null
        }
    }

    private inline fun notifyListening(listener: Callback, send: Callback.() -> Unit) {
        if (activeCallback !== listener || !recorder.isRecording.value) return
        try {
            listener.send()
        } catch (_: RemoteException) {
            onCancel(listener)
        }
    }

    private fun preview(listener: Callback, samples: FloatArray) {
        if (activeCallback !== listener || !recorder.isRecording.value || previewJob?.isActive == true) return
        previewJob = scope.launch {
            try {
                val result = app.transcriptionEngine.transcribe(samples, languageOverride = requestedLanguage)
                if (result.text.isNotBlank()) {
                    val text = app.postProcessTranscript(result.text)
                    notifyListening(listener) {
                        partialResults(Bundle().apply {
                            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
                        })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("NanoVoice", "Preview failed, keeping final recognition active", e)
            }
        }
    }

    private fun failListening(listener: Callback, error: Int) {
        onCancel(listener)
        safeError(listener, error)
    }

    override fun onStopListening(listener: Callback?) {
        val cb = listener ?: activeCallback ?: return
        finishListeningAndTranscribe(cb)
    }

    override fun onCancel(listener: Callback?) {
        if (listener != null && listener !== activeCallback) return
        previewJob?.cancel()
        previewJob = null
        transcribeJob?.cancel()
        transcribeJob = null
        recorder.cancel()
        audioFocusManager.onDictationEnd(endedNormally = false)
        activeCallback = null
    }

    private fun finishListeningAndTranscribe(callback: Callback) {
        if (activeCallback !== callback) return
        if (!recorder.isRecording.value) return

        previewJob?.cancel()
        previewJob = null
        val samples = recorder.stop()
        audioFocusManager.onDictationEnd(endedNormally = true)
        try {
            callback.endOfSpeech()
        } catch (_: RemoteException) {
            activeCallback = null
            return
        }

        val langOverride = requestedLanguage
        val callerPkg = callingPackageHint
        transcribeJob?.cancel()
        transcribeJob = scope.launch {
            try {
                val result = app.transcriptionEngine.transcribe(
                    rawAudio = samples,
                    languageOverride = langOverride
                )
                if (activeCallback !== callback) return@launch
                val text = app.postProcessTranscript(result.text)
                if (text.isBlank()) {
                    safeError(callback, SpeechRecognizer.ERROR_NO_MATCH)
                } else {
                    callback.results(Bundle().apply {
                        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
                        putFloatArray(
                            SpeechRecognizer.CONFIDENCE_SCORES,
                            floatArrayOf(result.avgTokenProb.coerceIn(0f, 1f))
                        )
                    })
                }
                activeCallback = null

                // Training is optional. It must never delay or suppress the terminal callback.
                val settings = app.settingsRepository.settings.value
                if (!settings.trainingLoggingEnabled || samples.isEmpty() ||
                    SensitiveFieldGuard.isPasswordOrAuthPackage(callerPkg)
                ) return@launch
                scope.launch(Dispatchers.Default) {
                    val trimmed = WavAudioWriter.trimWithPadding(samples)
                    val effective = if (trimmed.isEmpty()) samples else trimmed
                    val stats = WavAudioWriter.computeStats(effective)
                    if (text.isNotEmpty() || WavAudioWriter.hasProbableSpeech(stats)) {
                        val nowMs = System.currentTimeMillis()
                        val uid = app.trainingLogRepository.nextUtteranceId(nowMs)
                        app.trainingLogRepository.logVoiceEvent(
                            event = VoiceLogEvent(
                                utteranceId = uid,
                                tsMs = nowMs,
                                audioFile = "audio/$uid.wav",
                                durationMs = stats.durationMs,
                                sampleRate = WavAudioWriter.DEFAULT_SAMPLE_RATE,
                                rmsDb = stats.rmsDb,
                                peakAmp = stats.peakAmp,
                                appPkg = callerPkg.ifBlank { "recognition_service" },
                                modelId = ModelSpec.MODEL_DIR_NAME,
                                language = (langOverride ?: settings.language).code,
                                transcriptMode = settings.transcriptMode.key,
                                rawAsrText = result.text,
                                vocabReplacedText = text,
                                finalInsertedText = text,
                                voiceCommandApplied = false,
                                avgTokenProb = result.avgTokenProb,
                                minTokenProb = result.minTokenProb,
                                lowConfTokens = result.lowConfTokens.map { LowConfTokenLog(it.text, it.prob) }
                            ),
                            pcmSamples = effective
                        )
                        if (text.isEmpty()) {
                            app.trainingLogRepository.logVoiceOutcome(
                                VoiceOutcomeEvent(
                                    utteranceId = uid,
                                    tsMs = nowMs,
                                    outcome = TrainingSchema.OUTCOME_EMPTY_OR_NO_SPEECH,
                                    asrMisunderstood = true,
                                    userFinalText = ""
                                )
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RemoteException) {
                if (activeCallback === callback) activeCallback = null
            } catch (_: Exception) {
                if (activeCallback === callback) {
                    activeCallback = null
                    safeError(callback, SpeechRecognizer.ERROR_CLIENT)
                }
            }
        }
    }

    private fun safeError(callback: Callback, errorCode: Int) {
        try {
            callback.error(errorCode)
        } catch (_: RemoteException) {
        }
    }

    override fun onDestroy() {
        transcribeJob?.cancel()
        recorder.cancel()
        if (::audioFocusManager.isInitialized) {
            audioFocusManager.release()
        }
        activeCallback = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val DEFAULT_SILENCE_TIMEOUT_MS = 1800L
        private const val DEFAULT_NO_SPEECH_TIMEOUT_MS = 6500L
    }
}
