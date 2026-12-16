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
import com.nanovoice.app.data.LanguageOption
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

    @Volatile
    private var activeCallback: Callback? = null
    private var requestedLanguage: LanguageOption? = null
    private var transcribeJob: Job? = null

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

        val started = recorder.start(
            vadCallbacks = object : AudioRecorder.VadCallbacks {
                override fun onRmsDb(rmsDb: Float) {
                    scope.launch {
                        try {
                            activeCallback?.rmsChanged(rmsDb)
                        } catch (_: RemoteException) {
                        }
                    }
                }

                override fun onSpeechStart() {
                    scope.launch {
                        try {
                            activeCallback?.beginningOfSpeech()
                        } catch (_: RemoteException) {
                        }
                    }
                }

                override fun onAutoSilenceTimeout() {
                    scope.launch {
                        val cb = activeCallback ?: return@launch
                        finishListeningAndTranscribe(cb)
                    }
                }
            },
            vadSilenceTimeoutMs = silenceMs,
            vadNoSpeechTimeoutMs = DEFAULT_NO_SPEECH_TIMEOUT_MS
        )

        if (!started) {
            activeCallback = null
            safeError(listener, SpeechRecognizer.ERROR_AUDIO)
            return
        }

        try {
            listener.readyForSpeech(Bundle())
        } catch (_: RemoteException) {
            recorder.cancel()
            activeCallback = null
        }
    }

    override fun onStopListening(listener: Callback?) {
        val cb = listener ?: activeCallback ?: return
        finishListeningAndTranscribe(cb)
    }

    override fun onCancel(listener: Callback?) {
        transcribeJob?.cancel()
        transcribeJob = null
        recorder.cancel()
        activeCallback = null
    }

    private fun finishListeningAndTranscribe(callback: Callback) {
        if (activeCallback !== callback) return
        if (!recorder.isRecording.value) return

        val samples = recorder.stop()
        try {
            callback.endOfSpeech()
        } catch (_: RemoteException) {
            activeCallback = null
            return
        }

        val langOverride = requestedLanguage
        transcribeJob?.cancel()
        transcribeJob = scope.launch {
            try {
                val result = app.transcriptionEngine.transcribe(
                    rawAudio = samples,
                    languageOverride = langOverride
                )
                if (activeCallback !== callback) return@launch
                activeCallback = null

                if (result.text.isEmpty()) {
                    safeError(callback, SpeechRecognizer.ERROR_NO_MATCH)
                } else {
                    val biasedText = app.applyAsrVocabularyBiasing(result.text)
                    val bundle = Bundle().apply {
                        putStringArrayList(
                            SpeechRecognizer.RESULTS_RECOGNITION,
                            arrayListOf(biasedText)
                        )
                        putFloatArray(
                            SpeechRecognizer.CONFIDENCE_SCORES,
                            floatArrayOf(1.0f)
                        )
                    }
                    try {
                        callback.results(bundle)
                    } catch (_: RemoteException) {
                    }
                }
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
        activeCallback = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val DEFAULT_SILENCE_TIMEOUT_MS = 1800L
        private const val DEFAULT_NO_SPEECH_TIMEOUT_MS = 6500L
    }
}
