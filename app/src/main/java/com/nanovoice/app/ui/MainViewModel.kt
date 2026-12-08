package com.nanovoice.app.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nanovoice.app.NanoVoiceApp
import com.nanovoice.app.asr.EngineState
import com.nanovoice.app.asr.TranscriptionResult
import com.nanovoice.app.audio.AudioRecorder
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.data.LanguageOption
import com.nanovoice.app.data.TranscriptMode
import com.nanovoice.app.download.DownloadState
import com.nanovoice.app.download.ModelDownloadService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SetupStatus(
    val hasMicPermission: Boolean = false,
    val isImeEnabled: Boolean = false,
    val isRecognitionServiceSelected: Boolean = false
)

data class TestDictationUiState(
    val isRecording: Boolean = false,
    val isTranscribing: Boolean = false,
    val amplitude: Float = 0f,
    val elapsedMs: Long = 0L,
    val lastResult: TranscriptionResult? = null,
    val error: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as NanoVoiceApp
    private val recorder = AudioRecorder()

    val settings: StateFlow<AppSettings> = app.settingsRepository.settings
    val downloadState: StateFlow<DownloadState> = app.modelDownloader.state
    val engineState: StateFlow<EngineState> = app.transcriptionEngine.state

    private val _setupStatus = MutableStateFlow(SetupStatus())
    val setupStatus: StateFlow<SetupStatus> = _setupStatus.asStateFlow()

    private val _testState = MutableStateFlow(TestDictationUiState())
    val testState: StateFlow<TestDictationUiState> = _testState.asStateFlow()

    init {
        refreshSystemStatus()
        viewModelScope.launch {
            recorder.amplitude.collect { amp ->
                _testState.value = _testState.value.copy(amplitude = amp)
            }
        }
        viewModelScope.launch {
            recorder.elapsedMs.collect { ms ->
                _testState.value = _testState.value.copy(elapsedMs = ms)
            }
        }
    }

    fun refreshSystemStatus() {
        val ctx = app.applicationContext
        val hasMic = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val imeEnabled = imm.enabledInputMethodList.any { it.packageName == ctx.packageName }

        val voiceService = try {
            Settings.Secure.getString(ctx.contentResolver, "voice_recognition_service") ?: ""
        } catch (_: Exception) {
            ""
        }
        val recognitionSelected = voiceService.contains(ctx.packageName)

        _setupStatus.value = SetupStatus(
            hasMicPermission = hasMic,
            isImeEnabled = imeEnabled,
            isRecognitionServiceSelected = recognitionSelected
        )
        app.modelDownloader.refreshState()
    }

    fun startModelDownload() {
        ModelDownloadService.startDownload(app.applicationContext)
    }

    fun cancelModelDownload() {
        ModelDownloadService.cancelDownload(app.applicationContext)
    }

    fun verifyModel() {
        viewModelScope.launch {
            app.modelDownloader.verifyExistingModel()
        }
    }

    fun deleteModel() {
        viewModelScope.launch {
            app.transcriptionEngine.unloadNow()
            app.modelDownloader.deleteModel()
        }
    }

    fun unloadModelNow() {
        viewModelScope.launch {
            app.transcriptionEngine.unloadNow()
        }
    }

    fun setTranscriptMode(mode: TranscriptMode) {
        app.settingsRepository.setTranscriptMode(mode)
    }

    fun setLanguage(language: LanguageOption) {
        app.settingsRepository.setLanguage(language)
    }

    fun setAutoSwitchBack(enabled: Boolean) {
        app.settingsRepository.setAutoSwitchBack(enabled)
    }

    fun setIdleUnloadTimeoutSec(seconds: Int) {
        app.settingsRepository.setIdleUnloadTimeoutSec(seconds)
        app.transcriptionEngine.rescheduleIdleTimer(seconds)
    }

    fun toggleTestRecording() {
        val current = _testState.value
        if (current.isTranscribing) return

        if (current.isRecording) {
            stopAndTranscribeTest()
        } else {
            startTestRecording()
        }
    }

    private fun startTestRecording() {
        if (!_setupStatus.value.hasMicPermission) {
            _testState.value = _testState.value.copy(error = "Microphone permission is required.")
            return
        }
        if (!app.transcriptionEngine.isModelAvailableOnDisk()) {
            _testState.value = _testState.value.copy(error = "Download the model first to test dictation.")
            return
        }
        if (!recorder.start()) {
            _testState.value = _testState.value.copy(error = "Could not open microphone.")
            return
        }
        _testState.value = _testState.value.copy(
            isRecording = true,
            isTranscribing = false,
            error = null
        )
    }

    private fun stopAndTranscribeTest() {
        val samples = recorder.stop()
        _testState.value = _testState.value.copy(
            isRecording = false,
            isTranscribing = true,
            amplitude = 0f,
            error = null
        )

        viewModelScope.launch {
            try {
                val result = app.transcriptionEngine.transcribe(samples)
                _testState.value = _testState.value.copy(
                    isTranscribing = false,
                    lastResult = result,
                    error = if (result.text.isEmpty()) "No speech detected." else null
                )
            } catch (e: Exception) {
                _testState.value = _testState.value.copy(
                    isTranscribing = false,
                    error = e.message ?: "Transcription failed"
                )
            }
        }
    }

    override fun onCleared() {
        recorder.cancel()
        super.onCleared()
    }
}
