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
import com.nanovoice.app.ime.HapticFeedbackHelper
import com.nanovoice.app.update.ReleaseInfo
import com.nanovoice.app.update.UpdateState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

data class SetupStatus(
    val hasMicPermission: Boolean = false,
    val isImeEnabled: Boolean = false,
    val isRecognitionServiceSelected: Boolean = false,
    val personalWordCount: Int = 0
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
    private val hapticPreview = HapticFeedbackHelper(application)

    val settings: StateFlow<AppSettings> = app.settingsRepository.settings
    val downloadState: StateFlow<DownloadState> = app.modelDownloader.state
    val engineState: StateFlow<EngineState> = app.transcriptionEngine.state
    val updateState: StateFlow<UpdateState> = app.appUpdater.state
    val currentVersionName: String = app.appUpdater.currentVersion

    private var updateDownloadJob: Job? = null

    private val _setupStatus = MutableStateFlow(SetupStatus())
    val setupStatus: StateFlow<SetupStatus> = _setupStatus.asStateFlow()

    private val _testState = MutableStateFlow(TestDictationUiState())
    val testState: StateFlow<TestDictationUiState> = _testState.asStateFlow()

    init {
        refreshSystemStatus()
        checkForUpdates(silent = true)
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
            isRecognitionServiceSelected = recognitionSelected,
            personalWordCount = app.dictionaryEngine.personalWordCount()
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

    // --- In-App Self-Updater ---
    fun checkForUpdates(silent: Boolean = false) {
        viewModelScope.launch {
            app.appUpdater.checkForUpdate(silent = silent)
        }
    }

    fun downloadAndInstallUpdate(release: ReleaseInfo, onReadyToInstall: (File) -> Unit) {
        updateDownloadJob?.cancel()
        updateDownloadJob = viewModelScope.launch {
            val file = app.appUpdater.downloadUpdate(release)
            if (file != null) {
                onReadyToInstall(file)
            }
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
    }

    fun canRequestPackageInstalls(): Boolean = app.appUpdater.canRequestPackageInstalls()
    fun buildInstallIntent(apkFile: File) = app.appUpdater.buildInstallIntent(apkFile)
    fun buildUnknownSourcesSettingsIntent() = app.appUpdater.buildUnknownSourcesSettingsIntent()

    // --- Voice Settings ---
    fun setTranscriptMode(mode: TranscriptMode) = app.settingsRepository.setTranscriptMode(mode)
    fun setLanguage(language: LanguageOption) = app.settingsRepository.setLanguage(language)
    fun setLiveStreamingDictation(enabled: Boolean) = app.settingsRepository.setLiveStreamingDictation(enabled)
    fun setIdleUnloadTimeoutSec(seconds: Int) {
        app.settingsRepository.setIdleUnloadTimeoutSec(seconds)
        app.transcriptionEngine.rescheduleIdleTimer(seconds)
    }

    // --- Typing, Autocorrect & Hinglish ---
    fun setAutocorrectEnabled(enabled: Boolean) = app.settingsRepository.setAutocorrectEnabled(enabled)
    fun setPredictionsEnabled(enabled: Boolean) = app.settingsRepository.setPredictionsEnabled(enabled)
    fun setHinglishEnabled(enabled: Boolean) = app.updateHinglishEnabled(enabled)
    fun setAutoCapitalization(enabled: Boolean) = app.settingsRepository.setAutoCapitalization(enabled)
    fun setDoubleSpacePeriod(enabled: Boolean) = app.settingsRepository.setDoubleSpacePeriod(enabled)
    fun setSwipeToTypeEnabled(enabled: Boolean) = app.settingsRepository.setSwipeToTypeEnabled(enabled)

    fun clearPersonalDictionary() {
        viewModelScope.launch {
            app.personalLanguageModelDb.clearAll(app.dictionaryEngine)
            app.rebuildSwipeTemplatesAsync()
            refreshSystemStatus()
        }
    }

    // --- Layout, Gestures & Haptics ---
    fun setShowNumberRow(enabled: Boolean) = app.settingsRepository.setShowNumberRow(enabled)
    fun setShowKeyPreviewPopup(enabled: Boolean) = app.settingsRepository.setShowKeyPreviewPopup(enabled)
    fun setLongPressDelayMs(ms: Int) = app.settingsRepository.setLongPressDelayMs(ms)
    fun setHapticEnabled(enabled: Boolean) {
        app.settingsRepository.setHapticEnabled(enabled)
        if (enabled) previewHaptic()
    }
    fun setHapticDurationMs(ms: Int) {
        app.settingsRepository.setHapticDurationMs(ms)
    }
    fun setHapticAmplitude(amplitude: Int) {
        app.settingsRepository.setHapticAmplitude(amplitude)
    }
    fun previewHaptic() {
        val s = app.settingsRepository.settings.value
        hapticPreview.enabled = s.hapticEnabled
        hapticPreview.durationMs = s.hapticDurationMs
        hapticPreview.amplitude = s.hapticAmplitude
        hapticPreview.tap()
    }

    // --- Test Dictation ---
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
