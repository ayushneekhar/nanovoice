package com.nanovoice.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nanovoice.app.MainActivity
import com.nanovoice.app.download.DownloadState
import com.nanovoice.app.ui.theme.NanoColors
import java.io.File

@Composable
fun MainScreen(
    viewModel: MainViewModel,
    pendingOpenSheet: String? = null,
    onConsumeOpenSheet: () -> Unit = {},
    onRequestMicPermission: () -> Unit,
    onRequestPhotosPermission: () -> Unit,
    onRequestSmsPermission: () -> Unit,
    onOpenAppInfoSettings: () -> Unit,
    onRequestDownloadWithNotifCheck: () -> Unit,
    onOpenImeSettings: () -> Unit,
    onShowImePicker: () -> Unit,
    onAddSwitchKeyboardTile: () -> Unit,
    onAddBankingModeTile: () -> Unit,
    onOpenVoiceInputSettings: () -> Unit,
    onOpenNotificationListenerSettings: () -> Unit,
    onInstallApk: (File) -> Unit,
    onShareTrainingZip: (File) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val downloadState by viewModel.downloadState.collectAsStateWithLifecycle()
    val engineState by viewModel.engineState.collectAsStateWithLifecycle()
    val setupStatus by viewModel.setupStatus.collectAsStateWithLifecycle()
    val testState by viewModel.testState.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val learnedWords by viewModel.learnedWords.collectAsStateWithLifecycle()
    val vocabReplacements by viewModel.vocabReplacements.collectAsStateWithLifecycle()
    val snippets by viewModel.snippets.collectAsStateWithLifecycle()
    val trainingStats by viewModel.trainingStats.collectAsStateWithLifecycle()
    val isExportingTrainingData by viewModel.isExportingTrainingData.collectAsStateWithLifecycle()
    val localView = LocalView.current

    var currentRoute by rememberSaveable { mutableStateOf(NanoRoute.Home) }
    var sandboxText by rememberSaveable { mutableStateOf("") }

    var showLanguageSheet by remember { mutableStateOf(false) }
    var showLearnedWordsSheet by remember { mutableStateOf(false) }
    var showVocabSheet by remember { mutableStateOf(false) }
    var showSnippetsSheet by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showClearDictDialog by remember { mutableStateOf(false) }
    var showClearTrainingDataDialog by remember { mutableStateOf(false) }

    LaunchedEffect(currentRoute) {
        if (currentRoute != NanoRoute.SpeechModel) viewModel.cancelTestRecording()
        if (currentRoute == NanoRoute.About) {
            viewModel.refreshTrainingStats()
        }
    }

    LaunchedEffect(pendingOpenSheet) {
        when (pendingOpenSheet) {
            MainActivity.SHEET_SNIPPETS -> {
                viewModel.refreshPowerUserStores()
                currentRoute = NanoRoute.Typing
                showSnippetsSheet = true
                onConsumeOpenSheet()
            }
            MainActivity.SHEET_VOCAB -> {
                viewModel.refreshPowerUserStores()
                currentRoute = NanoRoute.Voice
                showVocabSheet = true
                onConsumeOpenSheet()
            }
        }
    }

    BackHandler(enabled = currentRoute != NanoRoute.Home) {
        currentRoute = NanoRoute.Home
    }

    AnimatedContent(
        targetState = currentRoute,
        transitionSpec = {
            val enteringSubScreen = targetState != NanoRoute.Home
            val duration = 180
            if (enteringSubScreen) {
                (slideInHorizontally(tween(duration)) { it / 5 } + fadeIn(tween(duration)))
                    .togetherWith(slideOutHorizontally(tween(duration)) { -it / 8 } + fadeOut(tween(duration)))
            } else {
                (slideInHorizontally(tween(duration)) { -it / 8 } + fadeIn(tween(duration)))
                    .togetherWith(slideOutHorizontally(tween(duration)) { it / 5 } + fadeOut(tween(duration)))
            }
        },
        label = "nano_route"
    ) { route ->
        when (route) {
            NanoRoute.Home -> HomeScreen(
                settings = settings,
                setupStatus = setupStatus,
                downloadState = downloadState,
                engineState = engineState,
                updateState = updateState,
                lastBenchmarkResult = testState.lastResult,
                currentVersion = viewModel.currentVersionName,
                sandboxText = sandboxText,
                onSandboxTextChange = { sandboxText = it },
                onClearSandbox = { sandboxText = "" },
                onNavigate = { currentRoute = it },
                onDownloadUpdate = { release -> viewModel.downloadAndInstallUpdate(release, onInstallApk) },
                onInstallApk = onInstallApk,
                onResumeKeyboard = {
                    viewModel.setBankingModeKeyboardPaused(false)
                    onOpenImeSettings()
                }
            )

            NanoRoute.Typing -> TypingSettingsScreen(
                settings = settings,
                learnedWordCount = setupStatus.personalWordCount,
                snippetCount = snippets.size,
                hasPhotosPermission = setupStatus.hasPhotosPermission,
                hasSmsPermission = setupStatus.hasSmsPermission,
                isNotificationListenerEnabled = setupStatus.isNotificationListenerComponentEnabled,
                isNotificationAccessGranted = setupStatus.isNotificationAccessGranted,
                isBankingModePaused = setupStatus.isImeComponentPaused,
                sandboxText = sandboxText,
                onSandboxTextChange = { sandboxText = it },
                onClearSandbox = { sandboxText = "" },
                onBack = { currentRoute = NanoRoute.Home },
                onToggleAutocorrect = { viewModel.setAutocorrectEnabled(it) },
                onTogglePredictions = { viewModel.setPredictionsEnabled(it) },
                onToggleHinglish = { viewModel.setHinglishEnabled(it) },
                onToggleSwipe = { viewModel.setSwipeToTypeEnabled(it) },
                onToggleAdaptiveTouch = { viewModel.setAdaptiveTouchCalibration(it) },
                onResetTouchCalibration = { viewModel.resetTouchCalibration() },
                onToggleInlineMath = { viewModel.setInlineMathEnabled(it) },
                onToggleAutoCap = { viewModel.setAutoCapitalization(it) },
                onToggleAutoSpacePunctuation = { viewModel.setAutoSpaceAfterPunctuation(it) },
                onToggleDoubleSpace = { viewModel.setDoubleSpacePeriod(it) },
                onToggleScreenshotToClipboard = { viewModel.setScreenshotToClipboard(it) },
                onToggleSmsOtpAutoDetect = { viewModel.setSmsOtpAutoDetect(it) },
                onToggleNotificationOtpListener = { viewModel.setNotificationOtpListenerEnabled(it) },
                onToggleBankingMode = { paused ->
                    viewModel.setBankingModeKeyboardPaused(paused)
                    if (paused) {
                        onShowMessage("NanoVoice keyboard paused for banking apps.")
                    } else {
                        onOpenImeSettings()
                    }
                },
                onResumeKeyboard = {
                    viewModel.setBankingModeKeyboardPaused(false)
                    onOpenImeSettings()
                },
                onOpenNotificationListenerSettings = onOpenNotificationListenerSettings,
                onShowImePicker = onShowImePicker,
                onOpenImeSettings = onOpenImeSettings,
                onAddSwitchKeyboardTile = onAddSwitchKeyboardTile,
                onAddBankingModeTile = onAddBankingModeTile,
                onRequestPhotosPermission = onRequestPhotosPermission,
                onRequestSmsPermission = onRequestSmsPermission,
                onOpenAppInfoSettings = onOpenAppInfoSettings,
                onOpenLearnedWords = {
                    viewModel.refreshLearnedWords()
                    showLearnedWordsSheet = true
                },
                onOpenSnippets = {
                    viewModel.refreshPowerUserStores()
                    showSnippetsSheet = true
                }
            )

            NanoRoute.LayoutAndFeel -> LayoutAndFeelScreen(
                settings = settings,
                sandboxText = sandboxText,
                onSandboxTextChange = { sandboxText = it },
                onClearSandbox = { sandboxText = "" },
                onBack = { currentRoute = NanoRoute.Home },
                onToggleNumberRow = { viewModel.setShowNumberRow(it) },
                onToggleKeyPreview = { viewModel.setShowKeyPreviewPopup(it) },
                onHeightPercentChange = { viewModel.setKeyboardHeightPercent(it) },
                onWidthPercentChange = { viewModel.setKeyboardWidthPercent(it) },
                onAlignmentChange = { viewModel.setKeyboardAlignment(it) },
                onResetKeyboardSize = { viewModel.resetKeyboardSize() },
                onLongPressDelayChange = { viewModel.setLongPressDelayMs(it) },
                onToggleHaptic = { viewModel.setHapticEnabled(it, localView) },
                onSelectHapticStyle = { viewModel.setHapticStyle(it, localView) },
                onHapticScaleChange = { viewModel.setHapticScale(it) },
                onHapticDurationChange = { viewModel.setHapticDurationMs(it) },
                onPreviewHaptic = { viewModel.previewHaptic(localView) }
            )

            NanoRoute.Voice -> VoiceSettingsScreen(
                settings = settings,
                vocabRuleCount = vocabReplacements.size,
                onBack = { currentRoute = NanoRoute.Home },
                onToggleLiveStreaming = { viewModel.setLiveStreamingDictation(it) },
                onTogglePauseMediaOnDictation = { viewModel.setPauseMediaOnDictation(it) },
                onToggleVoiceCommands = { viewModel.setVoiceCommandsEnabled(it) },
                onToggleVocabBiasing = { viewModel.setVocabBiasingEnabled(it) },
                onToggleNormalizeNumbers = { viewModel.setNormalizeNumbers(it) },
                onSelectMode = { viewModel.setTranscriptMode(it) },
                onOpenLanguagePicker = { showLanguageSheet = true },
                onOpenVocabularyManager = {
                    viewModel.refreshPowerUserStores()
                    showVocabSheet = true
                }
            )

            NanoRoute.SpeechModel -> SpeechModelScreen(
                settings = settings,
                downloadState = downloadState,
                engineState = engineState,
                testState = testState,
                amplitude = viewModel.testAmplitude,
                canTest = setupStatus.hasMicPermission && downloadState is DownloadState.Ready,
                onBack = { currentRoute = NanoRoute.Home },
                onDownload = onRequestDownloadWithNotifCheck,
                onCancel = { viewModel.cancelModelDownload() },
                onVerify = { viewModel.verifyModel() },
                onRequestDelete = { showDeleteDialog = true },
                onSelectIdleTimeout = { viewModel.setIdleUnloadTimeoutSec(it) },
                onUnloadNow = { viewModel.unloadModelNow() },
                onToggleRecord = { viewModel.toggleTestRecording() }
            )

            NanoRoute.About -> AboutScreen(
                currentVersion = viewModel.currentVersionName,
                status = setupStatus,
                downloadState = downloadState,
                updateState = updateState,
                trainingLoggingEnabled = settings.trainingLoggingEnabled,
                trainingStats = trainingStats,
                isExportingTrainingData = isExportingTrainingData,
                onBack = { currentRoute = NanoRoute.Home },
                onRequestMic = onRequestMicPermission,
                onRequestPhotos = onRequestPhotosPermission,
                onRequestSms = onRequestSmsPermission,
                onOpenAppInfo = onOpenAppInfoSettings,
                onOpenImeSettings = onOpenImeSettings,
                onShowImePicker = onShowImePicker,
                onOpenVoiceInputSettings = onOpenVoiceInputSettings,
                onOpenSpeechModel = { currentRoute = NanoRoute.SpeechModel },
                onCheckForUpdates = { viewModel.checkForUpdates(silent = false) },
                onDownloadUpdate = { release -> viewModel.downloadAndInstallUpdate(release, onInstallApk) },
                onCancelUpdate = { viewModel.cancelUpdateDownload() },
                onInstallApk = onInstallApk,
                onToggleTrainingLogging = { viewModel.setTrainingLoggingEnabled(it) },
                onExportTrainingData = {
                    viewModel.exportTrainingDataZip { file, error ->
                        when {
                            file != null -> onShareTrainingZip(file)
                            error != null -> onShowMessage("Export failed: $error")
                            else -> onShowMessage("No training data logged yet.")
                        }
                    }
                },
                onRequestClearTrainingData = { showClearTrainingDataDialog = true }
            )
        }
    }

    if (showLanguageSheet) {
        LanguagePickerSheet(
            selectedLanguage = settings.language,
            onDismiss = { showLanguageSheet = false },
            onSelect = { option ->
                viewModel.setLanguage(option)
                showLanguageSheet = false
            }
        )
    }

    if (showLearnedWordsSheet) {
        LearnedWordsManagerSheet(
            words = learnedWords,
            onDismiss = { showLearnedWordsSheet = false },
            onAddWord = { viewModel.addProtectedWord(it) },
            onDeleteWord = { viewModel.deleteLearnedWord(it) },
            onRequestClearAll = {
                showLearnedWordsSheet = false
                showClearDictDialog = true
            }
        )
    }

    if (showVocabSheet) {
        VocabularyManagerSheet(
            entries = vocabReplacements,
            onDismiss = { showVocabSheet = false },
            onSaveEntry = { spoken, replacement, editId ->
                viewModel.upsertVocabReplacement(spoken, replacement, editId)
            },
            onDeleteEntry = { id -> viewModel.deleteVocabReplacement(id) },
            onResetDefaults = { viewModel.resetDefaultVocabReplacements() }
        )
    }

    if (showSnippetsSheet) {
        SnippetsManagerSheet(
            snippets = snippets,
            onDismiss = { showSnippetsSheet = false },
            onSaveSnippet = { trigger, expansion, editId ->
                viewModel.upsertSnippet(trigger, expansion, editId)
            },
            onDeleteSnippet = { id -> viewModel.deleteSnippet(id) }
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            containerColor = NanoColors.Card,
            titleContentColor = NanoColors.TextPrimary,
            textContentColor = NanoColors.TextSecondary,
            title = { Text("Delete speech model?") },
            text = {
                Text("This removes the local speech model from storage. You can download it again anytime.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                        viewModel.deleteModel()
                    }
                ) {
                    Text("Delete", color = NanoColors.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Cancel", color = NanoColors.TextSecondary)
                }
            }
        )
    }

    if (showClearDictDialog) {
        AlertDialog(
            onDismissRequest = { showClearDictDialog = false },
            containerColor = NanoColors.Card,
            titleContentColor = NanoColors.TextPrimary,
            textContentColor = NanoColors.TextSecondary,
            title = { Text("Clear learned words?") },
            text = {
                Text("This removes all locally learned and protected words from your personal dictionary.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDictDialog = false
                        viewModel.clearPersonalDictionary()
                    }
                ) {
                    Text("Clear", color = NanoColors.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDictDialog = false }) {
                    Text("Cancel", color = NanoColors.TextSecondary)
                }
            }
        )
    }

    if (showClearTrainingDataDialog) {
        AlertDialog(
            onDismissRequest = { showClearTrainingDataDialog = false },
            containerColor = NanoColors.Card,
            titleContentColor = NanoColors.TextPrimary,
            textContentColor = NanoColors.TextSecondary,
            title = { Text("Clear all training data?") },
            text = {
                Text("This permanently deletes all locally logged typing JSONL files, voice outcome logs, and recorded WAV audio clips.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearTrainingDataDialog = false
                        viewModel.clearAllTrainingData {
                            onShowMessage("All training data cleared.")
                        }
                    }
                ) {
                    Text("Clear All", color = NanoColors.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearTrainingDataDialog = false }) {
                    Text("Cancel", color = NanoColors.TextSecondary)
                }
            }
        )
    }
}
