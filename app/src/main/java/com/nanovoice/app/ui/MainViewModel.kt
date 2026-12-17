package com.nanovoice.app.ui

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nanovoice.app.NanoVoiceApp
import com.nanovoice.app.asr.EngineState
import com.nanovoice.app.asr.TranscriptionResult
import com.nanovoice.app.asr.VocabReplacementEntry
import com.nanovoice.app.audio.AudioRecorder
import com.nanovoice.app.audio.DictationAudioFocusManager
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.data.HapticStyle
import com.nanovoice.app.data.KeyboardAlignment
import com.nanovoice.app.data.LanguageOption
import com.nanovoice.app.data.TranscriptMode
import com.nanovoice.app.download.DownloadState
import com.nanovoice.app.download.ModelDownloadService
import com.nanovoice.app.ime.HapticFeedbackHelper
import com.nanovoice.app.ime.NanoVoiceImeService
import com.nanovoice.app.keyboard.clipboard.OtpNotificationListenerService
import com.nanovoice.app.keyboard.clipboard.ScreenshotClipboardObserver
import com.nanovoice.app.keyboard.clipboard.SmsOtpObserver
import com.nanovoice.app.keyboard.dict.PersonalWordStat
import com.nanovoice.app.keyboard.snippets.SnippetEntry
import com.nanovoice.app.training.TrainingLogStats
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
    val hasPhotosPermission: Boolean = false,
    val hasSmsPermission: Boolean = false,
    val isImeEnabled: Boolean = false,
    val isImeSelected: Boolean = false,
    val isRecognitionServiceSelected: Boolean = false,
    val personalWordCount: Int = 0,
    val isNotificationListenerComponentEnabled: Boolean = true,
    val isNotificationAccessGranted: Boolean = false,
    val isImeComponentPaused: Boolean = false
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
    private val audioFocusManager = DictationAudioFocusManager(application)
    private val hapticPreview = HapticFeedbackHelper(application)

    val settings: StateFlow<AppSettings> = app.settingsRepository.settings
    val downloadState: StateFlow<DownloadState> = app.modelDownloader.state
    val engineState: StateFlow<EngineState> = app.transcriptionEngine.state
    val updateState: StateFlow<UpdateState> = app.appUpdater.state
    val vocabReplacements: StateFlow<List<VocabReplacementEntry>> = app.vocabReplacements
    val snippets: StateFlow<List<SnippetEntry>> = app.snippets
    val trainingStats: StateFlow<TrainingLogStats> = app.trainingLogRepository.stats
    val currentVersionName: String = app.appUpdater.currentVersion

    private var updateDownloadJob: Job? = null

    private val _isExportingTrainingData = MutableStateFlow(false)
    val isExportingTrainingData: StateFlow<Boolean> = _isExportingTrainingData.asStateFlow()

    private val _setupStatus = MutableStateFlow(SetupStatus())
    val setupStatus: StateFlow<SetupStatus> = _setupStatus.asStateFlow()

    private val _learnedWords = MutableStateFlow<List<Pair<String, PersonalWordStat>>>(emptyList())
    val learnedWords: StateFlow<List<Pair<String, PersonalWordStat>>> = _learnedWords.asStateFlow()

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
        val hasPhotos = ScreenshotClipboardObserver.hasPhotosPermission(ctx)
        val hasSms = SmsOtpObserver.hasSmsPermission(ctx)

        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val imeEnabled = imm.enabledInputMethodList.any { it.packageName == ctx.packageName }

        val defaultIme = try {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        } catch (_: Exception) {
            ""
        }
        val imeSelected = if (defaultIme.isBlank()) {
            imeEnabled
        } else {
            defaultIme.contains(ctx.packageName)
        }

        val voiceService = try {
            Settings.Secure.getString(ctx.contentResolver, "voice_recognition_service") ?: ""
        } catch (_: Exception) {
            ""
        }
        val recognitionSelected = voiceService.contains(ctx.packageName)

        val pm = ctx.packageManager
        val notifListenerComponent = ComponentName(ctx, OtpNotificationListenerService::class.java)
        val notifListenerState = runCatching {
            pm.getComponentEnabledSetting(notifListenerComponent)
        }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        val notifListenerEnabled = BankingCompatibilityHelper.isComponentEnabled(
            componentEnabledSetting = notifListenerState,
            defaultEnabledInManifest = true
        )

        val enabledNotifListeners = try {
            Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: ""
        } catch (_: Exception) {
            ""
        }
        val notifAccessGranted = BankingCompatibilityHelper.isNotificationListenerEnabled(
            enabledListenersSetting = enabledNotifListeners,
            packageName = ctx.packageName,
            serviceClassName = OtpNotificationListenerService::class.java.name
        )

        val imeComponent = ComponentName(ctx, NanoVoiceImeService::class.java)
        val imeComponentState = runCatching {
            pm.getComponentEnabledSetting(imeComponent)
        }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        val imeComponentPaused = !BankingCompatibilityHelper.isComponentEnabled(
            componentEnabledSetting = imeComponentState,
            defaultEnabledInManifest = true
        )

        val learned = app.dictionaryEngine.listPersonalWords()
        _learnedWords.value = learned
        _setupStatus.value = SetupStatus(
            hasMicPermission = hasMic,
            hasPhotosPermission = hasPhotos,
            hasSmsPermission = hasSms,
            isImeEnabled = imeEnabled,
            isImeSelected = imeSelected,
            isRecognitionServiceSelected = recognitionSelected,
            personalWordCount = learned.size,
            isNotificationListenerComponentEnabled = notifListenerEnabled,
            isNotificationAccessGranted = notifAccessGranted,
            isImeComponentPaused = imeComponentPaused
        )
        app.modelDownloader.refreshState()
        app.trainingLogRepository.refreshStats()
    }

    fun refreshTrainingStats() {
        app.trainingLogRepository.refreshStats()
    }

    fun refreshLearnedWords() {
        val learned = app.dictionaryEngine.listPersonalWords()
        _learnedWords.value = learned
        _setupStatus.value = _setupStatus.value.copy(personalWordCount = learned.size)
    }

    fun addProtectedWord(rawWord: String) {
        val cleaned = rawWord.trim().lowercase()
        if (cleaned.isEmpty()) return
        val nowMs = System.currentTimeMillis()
        app.dictionaryEngine.protectWordFromAutocorrect(cleaned, nowMs)
        refreshLearnedWords()
        viewModelScope.launch {
            app.personalLanguageModelDb.protectWord(cleaned, nowMs)
            app.rebuildSwipeTemplatesAsync()
        }
    }

    fun deleteLearnedWord(word: String) {
        app.dictionaryEngine.forgetWord(word)
        refreshLearnedWords()
        viewModelScope.launch {
            app.personalLanguageModelDb.forgetWord(word)
            app.rebuildSwipeTemplatesAsync()
        }
    }

    fun startModelDownload() = ModelDownloadService.startDownload(app.applicationContext)
    fun cancelModelDownload() = ModelDownloadService.cancelDownload(app.applicationContext)

    fun verifyModel() {
        viewModelScope.launch { app.modelDownloader.verifyExistingModel() }
    }

    fun deleteModel() {
        viewModelScope.launch {
            app.transcriptionEngine.unloadNow()
            app.modelDownloader.deleteModel()
        }
    }

    fun unloadModelNow() {
        viewModelScope.launch { app.transcriptionEngine.unloadNow() }
    }

    // --- In-App Self-Updater ---
    fun checkForUpdates(silent: Boolean = false) {
        viewModelScope.launch { app.appUpdater.checkForUpdate(silent = silent) }
    }

    fun downloadAndInstallUpdate(release: ReleaseInfo, onReadyToInstall: (File) -> Unit) {
        updateDownloadJob?.cancel()
        updateDownloadJob = viewModelScope.launch {
            val file = app.appUpdater.downloadUpdate(release)
            if (file != null) onReadyToInstall(file)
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
    fun setVoiceCommandsEnabled(enabled: Boolean) = app.settingsRepository.setVoiceCommandsEnabled(enabled)
    fun setVocabBiasingEnabled(enabled: Boolean) = app.settingsRepository.setVocabBiasingEnabled(enabled)
    fun setPauseMediaOnDictation(enabled: Boolean) = app.settingsRepository.setPauseMediaOnDictation(enabled)
    fun setTrainingLoggingEnabled(enabled: Boolean) = app.settingsRepository.setTrainingLoggingEnabled(enabled)

    fun exportTrainingDataZip(onResult: (File?, String?) -> Unit) {
        if (_isExportingTrainingData.value) return
        _isExportingTrainingData.value = true
        viewModelScope.launch {
            try {
                val zipFile = app.trainingLogRepository.exportToZip()
                onResult(zipFile, null)
            } catch (e: Exception) {
                onResult(null, e.message ?: "Export failed")
            } finally {
                _isExportingTrainingData.value = false
            }
        }
    }

    fun clearAllTrainingData(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            runCatching { app.trainingLogRepository.clearAll() }
            onDone()
        }
    }
    fun setIdleUnloadTimeoutSec(seconds: Int) {
        app.settingsRepository.setIdleUnloadTimeoutSec(seconds)
        app.transcriptionEngine.rescheduleIdleTimer(seconds)
    }

    // --- Personal Vocabulary & Snippets ---
    fun refreshPowerUserStores() {
        viewModelScope.launch { app.refreshPowerUserStores() }
    }

    fun upsertVocabReplacement(spoken: String, replacement: String, editingId: Long? = null) {
        viewModelScope.launch { app.upsertVocabReplacement(spoken, replacement, editingId) }
    }

    fun deleteVocabReplacement(id: Long) {
        viewModelScope.launch { app.deleteVocabReplacement(id) }
    }

    fun resetDefaultVocabReplacements() {
        viewModelScope.launch { app.resetDefaultVocabReplacements() }
    }

    fun upsertSnippet(trigger: String, expansion: String, editingId: Long? = null) {
        viewModelScope.launch { app.upsertSnippet(trigger, expansion, editingId) }
    }

    fun deleteSnippet(id: Long) {
        viewModelScope.launch { app.deleteSnippet(id) }
    }

    // --- Typing, Autocorrect, Hinglish & Clipboard ---
    fun setAutocorrectEnabled(enabled: Boolean) = app.settingsRepository.setAutocorrectEnabled(enabled)
    fun setPredictionsEnabled(enabled: Boolean) = app.settingsRepository.setPredictionsEnabled(enabled)
    fun setHinglishEnabled(enabled: Boolean) = app.updateHinglishEnabled(enabled)
    fun setAutoCapitalization(enabled: Boolean) = app.settingsRepository.setAutoCapitalization(enabled)
    fun setAutoSpaceAfterPunctuation(enabled: Boolean) = app.settingsRepository.setAutoSpaceAfterPunctuation(enabled)
    fun setDoubleSpacePeriod(enabled: Boolean) = app.settingsRepository.setDoubleSpacePeriod(enabled)
    fun setSwipeToTypeEnabled(enabled: Boolean) = app.settingsRepository.setSwipeToTypeEnabled(enabled)
    fun setInlineMathEnabled(enabled: Boolean) = app.settingsRepository.setInlineMathEnabled(enabled)
    fun setScreenshotToClipboard(enabled: Boolean) = app.settingsRepository.setScreenshotToClipboard(enabled)
    fun setSmsOtpAutoDetect(enabled: Boolean) = app.settingsRepository.setSmsOtpAutoDetect(enabled)

    // --- Banking App Compatibility ---
    fun setNotificationOtpListenerEnabled(enabled: Boolean) {
        val ctx = app.applicationContext
        val component = ComponentName(ctx, OtpNotificationListenerService::class.java)
        val newState = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        runCatching {
            ctx.packageManager.setComponentEnabledSetting(
                component,
                newState,
                PackageManager.DONT_KILL_APP
            )
        }
        app.settingsRepository.setNotificationOtpListenerEnabled(enabled)
        refreshSystemStatus()
    }

    fun setBankingModeKeyboardPaused(paused: Boolean) {
        val ctx = app.applicationContext
        val component = ComponentName(ctx, NanoVoiceImeService::class.java)
        val newState = if (paused) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        runCatching {
            ctx.packageManager.setComponentEnabledSetting(
                component,
                newState,
                PackageManager.DONT_KILL_APP
            )
        }
        refreshSystemStatus()
    }

    fun clearPersonalDictionary() {
        viewModelScope.launch {
            app.personalLanguageModelDb.clearAll(app.dictionaryEngine)
            app.rebuildSwipeTemplatesAsync()
            refreshLearnedWords()
        }
    }

    // --- Layout, Size, Gestures & Haptics ---
    fun setShowNumberRow(enabled: Boolean) = app.settingsRepository.setShowNumberRow(enabled)
    fun setShowKeyPreviewPopup(enabled: Boolean) = app.settingsRepository.setShowKeyPreviewPopup(enabled)
    fun setLongPressDelayMs(ms: Int) = app.settingsRepository.setLongPressDelayMs(ms)
    fun setKeyboardHeightPercent(percent: Int) = app.settingsRepository.setKeyboardHeightPercent(percent)
    fun setKeyboardWidthPercent(percent: Int) = app.settingsRepository.setKeyboardWidthPercent(percent)
    fun setKeyboardAlignment(alignment: KeyboardAlignment) = app.settingsRepository.setKeyboardAlignment(alignment)
    fun resetKeyboardSize() = app.settingsRepository.resetKeyboardSize()

    fun setHapticEnabled(enabled: Boolean, anchorView: View? = null) {
        app.settingsRepository.setHapticEnabled(enabled)
        if (enabled) previewHaptic(anchorView)
    }

    fun setHapticStyle(style: HapticStyle, anchorView: View? = null) {
        app.settingsRepository.setHapticStyle(style)
        previewHaptic(anchorView)
    }

    fun setHapticScale(scale: Float) = app.settingsRepository.setHapticScale(scale)
    fun setHapticDurationMs(ms: Int) = app.settingsRepository.setHapticDurationMs(ms)

    fun previewHaptic(anchorView: View? = null) {
        hapticPreview.applySettings(app.settingsRepository.settings.value)
        hapticPreview.tap(anchorView)
    }

    // --- Test Dictation ---
    fun toggleTestRecording() {
        val current = _testState.value
        if (current.isTranscribing) return
        if (current.isRecording) stopAndTranscribeTest() else startTestRecording()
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
        audioFocusManager.onDictationStart(app.settingsRepository.settings.value.pauseMediaOnDictation)
        if (!recorder.start()) {
            audioFocusManager.onDictationEnd(endedNormally = false)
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
        audioFocusManager.onDictationEnd(endedNormally = true)
        _testState.value = _testState.value.copy(
            isRecording = false,
            isTranscribing = true,
            amplitude = 0f,
            error = null
        )

        viewModelScope.launch {
            try {
                val rawResult = app.transcriptionEngine.transcribe(samples)
                val biased = if (rawResult.text.isNotEmpty()) {
                    rawResult.copy(text = app.applyAsrVocabularyBiasing(rawResult.text))
                } else {
                    rawResult
                }
                _testState.value = _testState.value.copy(
                    isTranscribing = false,
                    lastResult = biased,
                    error = if (biased.text.isEmpty()) "No speech detected." else null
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
        audioFocusManager.release()
        super.onCleared()
    }
}
