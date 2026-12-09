package com.nanovoice.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nanovoice.app.asr.EngineState
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.data.HapticStyle
import com.nanovoice.app.data.KeyboardAlignment
import com.nanovoice.app.data.LanguageOption
import com.nanovoice.app.data.ModelSpec
import com.nanovoice.app.data.TranscriptMode
import com.nanovoice.app.download.DownloadState
import com.nanovoice.app.keyboard.dict.PersonalWordStat
import com.nanovoice.app.ui.theme.NanoColors
import com.nanovoice.app.update.ReleaseInfo
import com.nanovoice.app.update.UpdateState
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    onRequestMicPermission: () -> Unit,
    onRequestPhotosPermission: () -> Unit,
    onRequestDownloadWithNotifCheck: () -> Unit,
    onOpenImeSettings: () -> Unit,
    onShowImePicker: () -> Unit,
    onOpenVoiceInputSettings: () -> Unit,
    onInstallApk: (File) -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val downloadState by viewModel.downloadState.collectAsStateWithLifecycle()
    val engineState by viewModel.engineState.collectAsStateWithLifecycle()
    val setupStatus by viewModel.setupStatus.collectAsStateWithLifecycle()
    val testState by viewModel.testState.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val learnedWords by viewModel.learnedWords.collectAsStateWithLifecycle()
    val localView = LocalView.current

    var showLanguageSheet by remember { mutableStateOf(false) }
    var showLearnedWordsSheet by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showClearDictDialog by remember { mutableStateOf(false) }
    var sandboxText by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NanoColors.Background)
            .statusBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        HeaderSection(
            engineState = engineState,
            modelReady = downloadState is DownloadState.Ready,
            onUnloadNow = { viewModel.unloadModelNow() }
        )

        if (updateState is UpdateState.UpdateAvailable ||
            updateState is UpdateState.Downloading ||
            updateState is UpdateState.Verifying ||
            updateState is UpdateState.ReadyToInstall
        ) {
            UpdateAvailableBanner(
                currentVersion = viewModel.currentVersionName,
                updateState = updateState,
                onDownload = { release ->
                    viewModel.downloadAndInstallUpdate(release, onInstallApk)
                },
                onCancel = { viewModel.cancelUpdateDownload() },
                onInstall = onInstallApk
            )
        }

        SetupChecklistCard(
            status = setupStatus,
            onRequestMic = onRequestMicPermission,
            onRequestPhotos = onRequestPhotosPermission,
            onOpenImeSettings = onOpenImeSettings,
            onShowImePicker = onShowImePicker,
            onOpenVoiceInputSettings = onOpenVoiceInputSettings
        )

        KeyboardSandboxCard(
            text = sandboxText,
            onTextChange = { sandboxText = it },
            onClear = { sandboxText = "" }
        )

        TypingAndPredictionsCard(
            settings = settings,
            learnedWordCount = setupStatus.personalWordCount,
            onToggleAutocorrect = { viewModel.setAutocorrectEnabled(it) },
            onTogglePredictions = { viewModel.setPredictionsEnabled(it) },
            onToggleHinglish = { viewModel.setHinglishEnabled(it) },
            onToggleSwipe = { viewModel.setSwipeToTypeEnabled(it) },
            onToggleAutoCap = { viewModel.setAutoCapitalization(it) },
            onToggleAutoSpacePunctuation = { viewModel.setAutoSpaceAfterPunctuation(it) },
            onToggleDoubleSpace = { viewModel.setDoubleSpacePeriod(it) },
            onOpenLearnedWords = {
                viewModel.refreshLearnedWords()
                showLearnedWordsSheet = true
            }
        )

        LayoutGesturesHapticsCard(
            settings = settings,
            hasPhotosPermission = setupStatus.hasPhotosPermission,
            onToggleScreenshotToClipboard = { viewModel.setScreenshotToClipboard(it) },
            onRequestPhotosPermission = onRequestPhotosPermission,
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

        VoiceSettingsCard(
            settings = settings,
            onSelectMode = { viewModel.setTranscriptMode(it) },
            onToggleLiveStreaming = { viewModel.setLiveStreamingDictation(it) },
            onOpenLanguagePicker = { showLanguageSheet = true },
            onSelectIdleTimeout = { viewModel.setIdleUnloadTimeoutSec(it) }
        )

        ModelManagerCard(
            downloadState = downloadState,
            onDownload = onRequestDownloadWithNotifCheck,
            onCancel = { viewModel.cancelModelDownload() },
            onVerify = { viewModel.verifyModel() },
            onRequestDelete = { showDeleteDialog = true }
        )

        TestDictationCard(
            testState = testState,
            engineState = engineState,
            canTest = setupStatus.hasMicPermission && downloadState is DownloadState.Ready,
            onToggleRecord = { viewModel.toggleTestRecording() }
        )

        AppUpdatesCard(
            currentVersion = viewModel.currentVersionName,
            updateState = updateState,
            onCheckForUpdates = { viewModel.checkForUpdates(silent = false) },
            onDownload = { release -> viewModel.downloadAndInstallUpdate(release, onInstallApk) },
            onCancel = { viewModel.cancelUpdateDownload() },
            onInstall = onInstallApk
        )

        Spacer(modifier = Modifier.height(24.dp))
    }

    if (showLanguageSheet) {
        ModalBottomSheet(
            onDismissRequest = { showLanguageSheet = false },
            containerColor = NanoColors.Card,
            contentColor = NanoColors.TextPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Spoken Language",
                    style = MaterialTheme.typography.titleMedium,
                    color = NanoColors.TextPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Auto-detect works across all 14 Cohere Transcribe 2 Nano languages.",
                    style = MaterialTheme.typography.bodySmall,
                    color = NanoColors.TextSecondary
                )
                Spacer(modifier = Modifier.height(12.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(360.dp)
                ) {
                    items(LanguageOption.entries) { option ->
                        val selected = option == settings.language
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) NanoColors.AccentSoft else Color.Transparent)
                                .clickable {
                                    viewModel.setLanguage(option)
                                    showLanguageSheet = false
                                }
                                .padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = option.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) NanoColors.Accent else NanoColors.TextPrimary
                            )
                            Text(
                                text = option.shortLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                color = if (selected) NanoColors.Accent else NanoColors.TextMuted
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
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

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            containerColor = NanoColors.Card,
            titleContentColor = NanoColors.TextPrimary,
            textContentColor = NanoColors.TextSecondary,
            title = { Text("Delete local model?") },
            text = {
                Text("This removes the 482 MB Cohere Transcribe 2 Nano ONNX weights from local storage. You can re-download anytime.")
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
            title = { Text("Clear learned personal dictionary?") },
            text = {
                Text("This resets your locally learned unigrams, bigrams, and protected Hinglish/custom words.")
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
}

@Composable
private fun HeaderSection(
    engineState: EngineState,
    modelReady: Boolean,
    onUnloadNow: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Text(
                text = "NanoVoice",
                style = MaterialTheme.typography.headlineSmall,
                color = NanoColors.TextPrimary
            )
            Text(
                text = "Daily-Driver Keyboard · Live Cohere Nano ASR",
                style = MaterialTheme.typography.bodySmall,
                color = NanoColors.TextSecondary
            )
        }

        val (statusLabel, statusColor, canUnload) = when {
            !modelReady -> Triple("No model", NanoColors.TextMuted, false)
            engineState == EngineState.UNLOADED -> Triple("ASR Idle · 0 MB", NanoColors.Accent, false)
            engineState == EngineState.LOADING -> Triple("Loading…", NanoColors.Accent, false)
            engineState == EngineState.TRANSCRIBING -> Triple("Live ASR…", NanoColors.Accent, false)
            else -> Triple("ASR Loaded · Tap", NanoColors.Accent, true)
        }

        Surface(
            shape = RoundedCornerShape(999.dp),
            color = if (modelReady) NanoColors.AccentSoft else NanoColors.Card,
            border = BorderStroke(1.dp, if (modelReady) NanoColors.Accent.copy(alpha = 0.35f) else NanoColors.Border),
            modifier = if (canUnload) Modifier.clickable { onUnloadNow() } else Modifier
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Memory,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor
                )
            }
        }
    }
}

@Composable
private fun KeyboardSandboxCard(
    text: String,
    onTextChange: (String) -> Unit,
    onClear: () -> Unit
) {
    NanoCard(
        title = "Try NanoVoice Keyboard",
        subtitle = "Test tap typing, swipe-to-type, long-press '.' popup, spacebar cursor, and top-right live mic"
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = onTextChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text(
                    text = "Tap here to test NanoVoice…",
                    color = NanoColors.TextMuted,
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            minLines = 2,
            maxLines = 4,
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = NanoColors.Accent,
                unfocusedBorderColor = NanoColors.Border,
                focusedContainerColor = NanoColors.Background,
                unfocusedContainerColor = NanoColors.Background,
                focusedTextColor = NanoColors.TextPrimary,
                unfocusedTextColor = NanoColors.TextPrimary,
                cursorColor = NanoColors.Accent
            ),
            trailingIcon = if (text.isNotEmpty()) {
                {
                    TextButton(onClick = onClear) {
                        Text("Clear", color = NanoColors.TextSecondary, fontSize = 12.sp)
                    }
                }
            } else {
                null
            }
        )
    }
}

@Composable
private fun TypingAndPredictionsCard(
    settings: AppSettings,
    learnedWordCount: Int,
    onToggleAutocorrect: (Boolean) -> Unit,
    onTogglePredictions: (Boolean) -> Unit,
    onToggleHinglish: (Boolean) -> Unit,
    onToggleSwipe: (Boolean) -> Unit,
    onToggleAutoCap: (Boolean) -> Unit,
    onToggleAutoSpacePunctuation: (Boolean) -> Unit,
    onToggleDoubleSpace: (Boolean) -> Unit,
    onOpenLearnedWords: () -> Unit
) {
    NanoCard(
        title = "Typing, Autocorrect & Hinglish",
        subtitle = "Self-improving on-device SQLite language model · Never autocorrects words you've already typed"
    ) {
        ToggleRow(
            title = "Autocorrect",
            subtitle = "QWERTY-proximity autocorrect on space; Backspace immediately undoes & protects your word",
            checked = settings.autocorrectEnabled,
            onCheckedChange = onToggleAutocorrect
        )
        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 12.dp))
        ToggleRow(
            title = "Word Predictions",
            subtitle = "3-slot prediction bar with learned bigrams · Long-press any chip to forget a word",
            checked = settings.predictionsEnabled,
            onCheckedChange = onTogglePredictions
        )
        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 12.dp))
        ToggleRow(
            title = "Hinglish / Romanized Hindi",
            subtitle = "Built-in everyday Hinglish vocabulary & swipe-to-type protection alongside English",
            checked = settings.hinglishEnabled,
            onCheckedChange = onToggleHinglish
        )
        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 12.dp))
        ToggleRow(
            title = "Swipe-to-Type (Glide Typing)",
            subtitle = "Continuous tapered mint ribbon trail with calibrated key-center decoding",
            checked = settings.swipeToTypeEnabled,
            onCheckedChange = onToggleSwipe
        )
        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 12.dp))
        ToggleRow(
            title = "Auto-Capitalization",
            subtitle = "Automatically capitalize the start of every sentence",
            checked = settings.autoCapitalization,
            onCheckedChange = onToggleAutoCap
        )
        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 12.dp))
        ToggleRow(
            title = "Auto-Space After Punctuation",
            subtitle = "Automatically insert a space after . , ! ? ; : with smart URL, email & number protection",
            checked = settings.autoSpaceAfterPunctuation,
            onCheckedChange = onToggleAutoSpacePunctuation
        )
        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 12.dp))
        ToggleRow(
            title = "Double-Space Period",
            subtitle = "Double-tap Spacebar to insert a period and space",
            checked = settings.doubleSpacePeriod,
            onCheckedChange = onToggleDoubleSpace
        )
        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 12.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { onOpenLearnedWords() }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Personal Learned Dictionary",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = NanoColors.TextPrimary
                )
                Text(
                    text = "$learnedWordCount learned words · Tap to view, add, or delete typos",
                    style = MaterialTheme.typography.bodySmall,
                    color = NanoColors.Accent
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                MetricPill(text = "Manage", highlight = true)
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowRight,
                    contentDescription = "Manage learned words",
                    tint = NanoColors.Accent
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LayoutGesturesHapticsCard(
    settings: AppSettings,
    hasPhotosPermission: Boolean,
    onToggleScreenshotToClipboard: (Boolean) -> Unit,
    onRequestPhotosPermission: () -> Unit,
    onToggleNumberRow: (Boolean) -> Unit,
    onToggleKeyPreview: (Boolean) -> Unit,
    onHeightPercentChange: (Int) -> Unit,
    onWidthPercentChange: (Int) -> Unit,
    onAlignmentChange: (KeyboardAlignment) -> Unit,
    onResetKeyboardSize: () -> Unit,
    onLongPressDelayChange: (Int) -> Unit,
    onToggleHaptic: (Boolean) -> Unit,
    onSelectHapticStyle: (HapticStyle) -> Unit,
    onHapticScaleChange: (Float) -> Unit,
    onHapticDurationChange: (Int) -> Unit,
    onPreviewHaptic: () -> Unit
) {
    NanoCard(
        title = "Layout, Size, Clipboard & Haptics",
        subtitle = "Adjustable height & width, Samsung-style screenshot paste, and LRA hardware clicks"
    ) {
        ToggleRow(
            title = "Screenshot to Clipboard",
            subtitle = "Auto-capture new screenshots into keyboard clipboard & quick-paste pill",
            checked = settings.screenshotToClipboard,
            onCheckedChange = onToggleScreenshotToClipboard
        )
        if (settings.screenshotToClipboard && !hasPhotosPermission) {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onRequestPhotosPermission,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.5f))
            ) {
                Icon(
                    imageVector = Icons.Rounded.Image,
                    contentDescription = null,
                    tint = NanoColors.Accent,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Grant Photos / Screenshots Access", fontSize = 12.sp, color = NanoColors.Accent)
            }
        }

        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 12.dp))
        ToggleRow(
            title = "Dedicated Number Row",
            subtitle = "Show 1–0 row above QWERTY",
            checked = settings.showNumberRow,
            onCheckedChange = onToggleNumberRow
        )
        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 12.dp))
        ToggleRow(
            title = "Key-Press Popup Preview",
            subtitle = "Show floating key character flag above finger when tapping",
            checked = settings.showKeyPreviewPopup,
            onCheckedChange = onToggleKeyPreview
        )
        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 12.dp))

        // Keyboard Height (Vertical) slider
        SliderRow(
            title = "Keyboard Height (Vertical)",
            valueLabel = "${settings.keyboardHeightPercent}%",
            subtitle = "70%–120% (default 88%) · Also adjustable live from the keyboard toolbar",
            value = settings.keyboardHeightPercent.toFloat(),
            range = AppSettings.MIN_KEYBOARD_HEIGHT_PERCENT.toFloat()..AppSettings.MAX_KEYBOARD_HEIGHT_PERCENT.toFloat(),
            onValueChange = { onHeightPercentChange(it.roundToInt()) },
            onValueChangeFinished = {}
        )
        Spacer(modifier = Modifier.height(6.dp))

        // Keyboard Width (Horizontal) slider
        SliderRow(
            title = "Keyboard Width (Horizontal)",
            valueLabel = "${settings.keyboardWidthPercent}%",
            subtitle = "75%–100% (default 100%) for comfortable one-handed reach",
            value = settings.keyboardWidthPercent.toFloat(),
            range = AppSettings.MIN_KEYBOARD_WIDTH_PERCENT.toFloat()..AppSettings.MAX_KEYBOARD_WIDTH_PERCENT.toFloat(),
            onValueChange = { onWidthPercentChange(it.roundToInt()) },
            onValueChangeFinished = {}
        )

        if (settings.keyboardWidthPercent < 100) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Horizontal Alignment",
                    style = MaterialTheme.typography.bodySmall,
                    color = NanoColors.TextSecondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    KeyboardAlignment.entries.forEach { align ->
                        val selected = settings.keyboardAlignment == align
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) NanoColors.AccentSoft else NanoColors.Background,
                            border = BorderStroke(1.dp, if (selected) NanoColors.Accent else NanoColors.Border),
                            modifier = Modifier.clickable { onAlignmentChange(align) }
                        ) {
                            Text(
                                text = align.label,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) NanoColors.Accent else NanoColors.TextSecondary
                            )
                        }
                    }
                }
            }
        }

        if (settings.keyboardHeightPercent != AppSettings.DEFAULT_KEYBOARD_HEIGHT_PERCENT ||
            settings.keyboardWidthPercent != AppSettings.DEFAULT_KEYBOARD_WIDTH_PERCENT
        ) {
            Spacer(modifier = Modifier.height(6.dp))
            TextButton(
                onClick = onResetKeyboardSize,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
            ) {
                Text("Reset size to default (88% H × 100% W)", fontSize = 12.sp, color = NanoColors.TextSecondary)
            }
        }

        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 12.dp))

        // Long-press delay slider
        SliderRow(
            title = "Long-Press Delay",
            valueLabel = "${settings.longPressDelayMs} ms",
            subtitle = "Stationary hold delay (flicking '.' left/right is always instant 0 ms)",
            value = settings.longPressDelayMs.toFloat(),
            range = AppSettings.MIN_LONG_PRESS_MS.toFloat()..AppSettings.MAX_LONG_PRESS_MS.toFloat(),
            onValueChange = { onLongPressDelayChange(it.roundToInt()) },
            onValueChangeFinished = {}
        )

        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 12.dp))
        ToggleRow(
            title = "Ultra-Sharp Haptics",
            subtitle = "Hardware LRA tactile clicks tuned for flagship linear motors (S23 Ultra)",
            checked = settings.hapticEnabled,
            onCheckedChange = onToggleHaptic
        )

        if (settings.hapticEnabled) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Haptic Style",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = NanoColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = settings.hapticStyle.description,
                style = MaterialTheme.typography.bodySmall,
                color = NanoColors.TextSecondary
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HapticStyle.entries.forEach { style ->
                    val selected = settings.hapticStyle == style
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) NanoColors.AccentSoft else NanoColors.Background,
                        border = BorderStroke(1.dp, if (selected) NanoColors.Accent else NanoColors.Border),
                        modifier = Modifier.clickable { onSelectHapticStyle(style) }
                    ) {
                        Text(
                            text = style.label,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) NanoColors.Accent else NanoColors.TextSecondary
                        )
                    }
                }
            }

            if (settings.hapticStyle == HapticStyle.SHARP_CLICK || settings.hapticStyle == HapticStyle.CRISP_TICK) {
                Spacer(modifier = Modifier.height(10.dp))
                SliderRow(
                    title = "Click Crispness / Scale",
                    valueLabel = "${(settings.hapticScale * 100f).roundToInt()}%",
                    subtitle = "Hardware primitive strength (0.30–1.00, default 85%)",
                    value = settings.hapticScale,
                    range = AppSettings.MIN_HAPTIC_SCALE..AppSettings.MAX_HAPTIC_SCALE,
                    onValueChange = { onHapticScaleChange(it) },
                    onValueChangeFinished = onPreviewHaptic
                )
            } else if (settings.hapticStyle == HapticStyle.ULTRA_SHORT_PULSE) {
                Spacer(modifier = Modifier.height(10.dp))
                SliderRow(
                    title = "Pulse Duration",
                    valueLabel = "${settings.hapticDurationMs} ms",
                    subtitle = "Max-amplitude ultra-short impulse (3–8 ms)",
                    value = settings.hapticDurationMs.toFloat(),
                    range = AppSettings.MIN_HAPTIC_DURATION_MS.toFloat()..AppSettings.MAX_HAPTIC_DURATION_MS.toFloat(),
                    onValueChange = { onHapticDurationChange(it.roundToInt()) },
                    onValueChangeFinished = onPreviewHaptic
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onPreviewHaptic() },
                shape = RoundedCornerShape(12.dp),
                color = NanoColors.Background,
                border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.45f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.TouchApp,
                        contentDescription = null,
                        tint = NanoColors.Accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Tap Repeatedly to Test Haptics (tuk-tuk-tuk)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = NanoColors.Accent
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LearnedWordsManagerSheet(
    words: List<Pair<String, PersonalWordStat>>,
    onDismiss: () -> Unit,
    onAddWord: (String) -> Unit,
    onDeleteWord: (String) -> Unit,
    onRequestClearAll: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var newWordInput by remember { mutableStateOf("") }

    val filtered = remember(words, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) words else words.filter { it.first.contains(q) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = NanoColors.Card,
        contentColor = NanoColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Learned Words (${words.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = NanoColors.TextPrimary
                    )
                    Text(
                        text = "Protected from autocorrect · Tap × to remove any accidental typo",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                }
                if (words.isNotEmpty()) {
                    TextButton(onClick = onRequestClearAll) {
                        Text("Clear All", color = NanoColors.Danger, fontSize = 12.sp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Add custom protected word row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = newWordInput,
                    onValueChange = { newWordInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = {
                        Text("Add custom / Hinglish word…", color = NanoColors.TextMuted, fontSize = 13.sp)
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NanoColors.Accent,
                        unfocusedBorderColor = NanoColors.Border,
                        focusedContainerColor = NanoColors.Background,
                        unfocusedContainerColor = NanoColors.Background,
                        focusedTextColor = NanoColors.TextPrimary,
                        unfocusedTextColor = NanoColors.TextPrimary,
                        cursorColor = NanoColors.Accent
                    )
                )
                Button(
                    onClick = {
                        val trimmed = newWordInput.trim()
                        if (trimmed.isNotEmpty()) {
                            onAddWord(trimmed)
                            newWordInput = ""
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NanoColors.Accent,
                        contentColor = Color.Black
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Add word", modifier = Modifier.size(18.dp))
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Filter box
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Search learned words…", color = NanoColors.TextMuted, fontSize = 13.sp) },
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = NanoColors.Accent,
                    unfocusedBorderColor = NanoColors.Border,
                    focusedContainerColor = NanoColors.Background,
                    unfocusedContainerColor = NanoColors.Background,
                    focusedTextColor = NanoColors.TextPrimary,
                    unfocusedTextColor = NanoColors.TextPrimary,
                    cursorColor = NanoColors.Accent
                )
            )

            Spacer(modifier = Modifier.height(10.dp))

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (words.isEmpty()) "No learned words yet — words you type appear here." else "No matching words.",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filtered, key = { it.first }) { (word, stat) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(NanoColors.Background)
                                .border(1.dp, NanoColors.Border, RoundedCornerShape(10.dp))
                                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = word,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = NanoColors.TextPrimary,
                                    fontWeight = FontWeight.Medium
                                )
                                MetricPill(text = "${stat.count}×", highlight = stat.explicitlyProtected)
                            }
                            IconButton(
                                onClick = { onDeleteWord(word) },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Delete $word",
                                    tint = NanoColors.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = NanoColors.TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = NanoColors.TextSecondary
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = NanoColors.Accent,
                uncheckedThumbColor = NanoColors.TextSecondary,
                uncheckedTrackColor = NanoColors.CardElevated,
                uncheckedBorderColor = NanoColors.Border
            )
        )
    }
}

@Composable
private fun SliderRow(
    title: String,
    valueLabel: String,
    subtitle: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = NanoColors.TextPrimary
            )
            MetricPill(text = valueLabel, highlight = true)
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = NanoColors.TextSecondary
        )
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = NanoColors.Accent,
                activeTrackColor = NanoColors.Accent,
                inactiveTrackColor = NanoColors.CardElevated
            )
        )
    }
}

@Composable
private fun NanoCard(
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = NanoColors.Card,
        border = BorderStroke(1.dp, NanoColors.Border)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = NanoColors.TextPrimary
            )
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = NanoColors.TextSecondary
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            content()
        }
    }
}

@Composable
private fun ModelManagerCard(
    downloadState: DownloadState,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onVerify: () -> Unit,
    onRequestDelete: () -> Unit
) {
    val totalMb = ModelSpec.TOTAL_BYTES / (1024f * 1024f)
    NanoCard(
        title = "Cohere Transcribe 2 Nano Model",
        subtitle = "melser/cohere-transcribe-2.0-nano-onnx · INT4 · %.0f MB".format(totalMb)
    ) {
        when (downloadState) {
            is DownloadState.NotDownloaded -> {
                val hasPartial = downloadState.partialBytes > 0L
                val partialMb = downloadState.partialBytes / (1024f * 1024f)
                if (hasPartial) {
                    Text(
                        text = "Paused at %.1f / %.1f MB — resumes cleanly via HTTP Range.".format(partialMb, totalMb),
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
                Button(
                    onClick = onDownload,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NanoColors.Accent,
                        contentColor = Color.Black
                    ),
                    contentPadding = PaddingValues(vertical = 12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (hasPartial) "Resume Download" else "Download Model (~482 MB)",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            is DownloadState.Downloading -> {
                val pct = (downloadState.progress * 100f).toInt().coerceIn(0, 100)
                val doneMb = downloadState.bytesDownloaded / (1024f * 1024f)
                val speedMb = downloadState.speedBytesPerSec / (1024f * 1024f)
                val animatedProgress by animateFloatAsState(
                    targetValue = downloadState.progress,
                    animationSpec = tween(200),
                    label = "dl_progress"
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${downloadState.currentFile} (${downloadState.fileIndex}/${downloadState.totalFiles})",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = NanoColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "$pct%",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = NanoColors.Accent
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = NanoColors.Accent,
                    trackColor = NanoColors.CardElevated
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val speedStr = if (speedMb > 0.05f) " · %.1f MB/s".format(speedMb) else ""
                    Text(
                        text = "%.1f / %.1f MB%s".format(doneMb, totalMb, speedStr),
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                    TextButton(
                        onClick = onCancel,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                    ) {
                        Text("Pause", color = NanoColors.TextPrimary)
                    }
                }
            }

            is DownloadState.Verifying -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = NanoColors.Accent
                    )
                    Column {
                        Text(
                            text = "Verifying SHA-256 checksums…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = NanoColors.TextPrimary
                        )
                        Text(
                            text = "${downloadState.currentFile} (${downloadState.fileIndex}/${downloadState.totalFiles})",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = NanoColors.TextSecondary
                        )
                    }
                }
            }

            is DownloadState.Ready -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            tint = NanoColors.Accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Ready · SHA-256 verified",
                            style = MaterialTheme.typography.bodyMedium,
                            color = NanoColors.Accent,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = onVerify) {
                            Text("Verify", color = NanoColors.TextSecondary, fontSize = 12.sp)
                        }
                        IconButton(
                            onClick = onRequestDelete,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Delete model",
                                tint = NanoColors.TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            is DownloadState.Error -> {
                Text(
                    text = downloadState.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = NanoColors.Danger
                )
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onDownload,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NanoColors.Accent,
                        contentColor = Color.Black
                    )
                ) {
                    Text("Resume Download", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun TestDictationCard(
    testState: TestDictationUiState,
    engineState: EngineState,
    canTest: Boolean,
    onToggleRecord: () -> Unit
) {
    val context = LocalContext.current

    NanoCard(
        title = "Benchmark Voice Model",
        subtitle = "Test local Cohere Transcribe 2 Nano latency and real-time factor"
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            !canTest -> NanoColors.CardElevated
                            testState.isRecording -> NanoColors.Danger
                            testState.isTranscribing -> NanoColors.CardElevated
                            else -> NanoColors.Accent
                        }
                    )
                    .clickable(enabled = canTest && !testState.isTranscribing) {
                        onToggleRecord()
                    },
                contentAlignment = Alignment.Center
            ) {
                when {
                    testState.isTranscribing -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.5.dp,
                            color = NanoColors.Accent
                        )
                    }
                    testState.isRecording -> {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = "Stop recording",
                            tint = Color.Black,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    else -> {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = "Start dictation test",
                            tint = if (canTest) Color.Black else NanoColors.TextMuted,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                val label = when {
                    !canTest -> "Complete model download & mic permission"
                    testState.isRecording -> {
                        val s = testState.elapsedMs / 1000L
                        "Listening · %d:%02d — tap to stop".format(s / 60, s % 60)
                    }
                    testState.isTranscribing -> {
                        if (engineState == EngineState.LOADING) "Loading ONNX sessions…" else "Transcribing locally…"
                    }
                    else -> "Tap mic and speak a sentence"
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (testState.isRecording) NanoColors.TextPrimary else NanoColors.TextSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))
                InlineLevelMeter(
                    amplitude = testState.amplitude,
                    active = testState.isRecording
                )
            }
        }

        if (testState.error != null) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = testState.error,
                style = MaterialTheme.typography.bodySmall,
                color = NanoColors.Danger
            )
        }

        val result = testState.lastResult
        if (result != null && result.text.isNotEmpty()) {
            Spacer(modifier = Modifier.height(14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(NanoColors.Background)
                    .border(1.dp, NanoColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp)
            ) {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = result.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = NanoColors.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("NanoVoice Transcript", result.text))
                                Toast.makeText(context, "Copied transcript", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "Copy transcript",
                                tint = NanoColors.TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MetricPill(text = "${result.inferenceMs} ms", highlight = true)
                        MetricPill(text = "%.1fx RTF".format(result.rtfx), highlight = true)
                        MetricPill(text = "%.1fs audio".format(result.audioDurationMs / 1000f))
                        if (result.modelLoadMs > 0L) {
                            MetricPill(text = "load ${result.modelLoadMs} ms")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineLevelMeter(amplitude: Float, active: Boolean) {
    val animated by animateFloatAsState(
        targetValue = if (active) amplitude else 0f,
        animationSpec = tween(70),
        label = "amp"
    )
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(18.dp)
    ) {
        val bars = 24
        val slot = size.width / bars
        val barW = slot * 0.5f
        val radius = CornerRadius(barW / 2f, barW / 2f)
        val center = bars / 2f
        for (i in 0 until bars) {
            val env = 1f - 0.55f * (abs(i - center) / center)
            val level = if (active) (animated * env).coerceIn(0.08f, 1f) else 0.14f
            val h = size.height * level
            val x = i * slot + (slot - barW) / 2f
            val y = (size.height - h) / 2f
            drawRoundRect(
                color = if (active) NanoColors.Accent else NanoColors.CardElevated,
                topLeft = Offset(x, y),
                size = Size(barW, h),
                cornerRadius = radius
            )
        }
    }
}

@Composable
private fun MetricPill(text: String, highlight: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (highlight) NanoColors.AccentSoft else NanoColors.CardElevated
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
            color = if (highlight) NanoColors.Accent else NanoColors.TextSecondary,
            fontSize = 11.sp
        )
    }
}

@Composable
private fun SetupChecklistCard(
    status: SetupStatus,
    onRequestMic: () -> Unit,
    onRequestPhotos: () -> Unit,
    onOpenImeSettings: () -> Unit,
    onShowImePicker: () -> Unit,
    onOpenVoiceInputSettings: () -> Unit
) {
    NanoCard(
        title = "System Setup",
        subtitle = "Set NanoVoice as your primary keyboard with built-in inline autofill, screenshot clipboard & live voice"
    ) {
        ChecklistRow(
            icon = Icons.Rounded.Mic,
            title = "Microphone Permission",
            subtitle = if (status.hasMicPermission) "Granted" else "Required for local audio capture",
            done = status.hasMicPermission,
            actionLabel = if (status.hasMicPermission) "Done" else "Grant",
            onClick = onRequestMic
        )
        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 10.dp))
        ChecklistRow(
            icon = Icons.Rounded.Image,
            title = "Photos / Screenshots Access",
            subtitle = if (status.hasPhotosPermission) "Granted · Auto-capturing new screenshots to clipboard" else "Auto-add new screenshots to keyboard clipboard for 1-tap paste",
            done = status.hasPhotosPermission,
            actionLabel = if (status.hasPhotosPermission) "Done" else "Grant",
            onClick = onRequestPhotos
        )
        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 10.dp))
        ChecklistRow(
            icon = Icons.Rounded.Keyboard,
            title = "NanoVoice Primary Keyboard",
            subtitle = if (status.isImeEnabled) "Enabled · Tap Switch to select as default" else "Enable in On-Screen Keyboard settings",
            done = status.isImeEnabled,
            actionLabel = if (status.isImeEnabled) "Switch" else "Enable",
            onClick = if (status.isImeEnabled) onShowImePicker else onOpenImeSettings
        )
        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 10.dp))
        ChecklistRow(
            icon = Icons.Rounded.RecordVoiceOver,
            title = "System Voice Input Service",
            subtitle = if (status.isRecognitionServiceSelected) {
                "Selected as default speech recognizer"
            } else {
                "Optional: use NanoVoice from other apps' speech recognizers"
            },
            done = status.isRecognitionServiceSelected,
            actionLabel = if (status.isRecognitionServiceSelected) "Active" else "Configure",
            onClick = onOpenVoiceInputSettings
        )
    }
}

@Composable
private fun ChecklistRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    done: Boolean,
    actionLabel: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (done) NanoColors.AccentSoft else NanoColors.CardElevated),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (done) Icons.Rounded.CheckCircle else icon,
                contentDescription = null,
                tint = if (done) NanoColors.Accent else NanoColors.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = NanoColors.TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = NanoColors.TextSecondary
            )
        }
        OutlinedButton(
            onClick = onClick,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, if (done) NanoColors.Border else NanoColors.Accent.copy(alpha = 0.5f)),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(
                text = actionLabel,
                fontSize = 12.sp,
                color = if (done) NanoColors.TextSecondary else NanoColors.Accent
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceSettingsCard(
    settings: AppSettings,
    onSelectMode: (TranscriptMode) -> Unit,
    onToggleLiveStreaming: (Boolean) -> Unit,
    onOpenLanguagePicker: () -> Unit,
    onSelectIdleTimeout: (Int) -> Unit
) {
    NanoCard(title = "Voice & Dictation Settings") {
        // Live On-the-Fly Transcription toggle
        ToggleRow(
            title = "Live On-the-Fly Transcription",
            subtitle = "Stream words directly into the text box while speaking (off = Transcribe on Stop)",
            checked = settings.liveStreamingDictation,
            onCheckedChange = onToggleLiveStreaming
        )

        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 14.dp))

        // Output Mode: Clean vs Verbatim
        Text(
            text = "Output Mode",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = NanoColors.TextPrimary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "Clean removes filler words and disfluencies; Verbatim keeps exact spoken words.",
            style = MaterialTheme.typography.bodySmall,
            color = NanoColors.TextSecondary
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(NanoColors.Background)
                .border(1.dp, NanoColors.Border, RoundedCornerShape(12.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TranscriptMode.entries.forEach { mode ->
                val selected = settings.transcriptMode == mode
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (selected) NanoColors.Accent else Color.Transparent)
                        .clickable { onSelectMode(mode) }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) Color.Black else NanoColors.TextSecondary
                    )
                }
            }
        }

        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 14.dp))

        // Language picker row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenLanguagePicker() }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = NanoColors.Accent,
                    modifier = Modifier.size(18.dp)
                )
                Column {
                    Text(
                        text = "Spoken Language",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = NanoColors.TextPrimary
                    )
                    Text(
                        text = settings.language.displayName,
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                }
            }
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowRight,
                contentDescription = "Choose language",
                tint = NanoColors.TextSecondary
            )
        }

        HorizontalDivider(color = NanoColors.Border, modifier = Modifier.padding(vertical = 14.dp))

        // Idle unload timeout
        Text(
            text = "Idle Memory Unload",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = NanoColors.TextPrimary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "Automatically free ONNX Runtime sessions from RAM after inactivity (~0 MB idle)",
            style = MaterialTheme.typography.bodySmall,
            color = NanoColors.TextSecondary
        )
        Spacer(modifier = Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AppSettings.IDLE_TIMEOUT_OPTIONS_SEC.forEach { sec ->
                val selected = settings.idleUnloadTimeoutSec == sec
                val label = if (sec < 60) "${sec}s" else "${sec / 60}m"
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) NanoColors.AccentSoft else NanoColors.Background,
                    border = BorderStroke(
                        1.dp,
                        if (selected) NanoColors.Accent else NanoColors.Border
                    ),
                    modifier = Modifier.clickable { onSelectIdleTimeout(sec) }
                ) {
                    Text(
                        text = label,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = if (selected) NanoColors.Accent else NanoColors.TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun UpdateAvailableBanner(
    currentVersion: String,
    updateState: UpdateState,
    onDownload: (ReleaseInfo) -> Unit,
    onCancel: () -> Unit,
    onInstall: (File) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = NanoColors.Card,
        border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(NanoColors.AccentSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = NanoColors.Accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    val title = when (updateState) {
                        is UpdateState.UpdateAvailable -> "Update Available · ${updateState.release.tagName}"
                        is UpdateState.Downloading -> "Downloading ${updateState.release.tagName}…"
                        is UpdateState.Verifying -> "Verifying ${updateState.release.tagName}…"
                        is UpdateState.ReadyToInstall -> "Ready to Install · ${updateState.release.tagName}"
                        else -> "Update Available"
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = NanoColors.Accent
                    )
                    Text(
                        text = "Current: v$currentVersion · Seamless in-place update",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                }
                when (updateState) {
                    is UpdateState.UpdateAvailable -> {
                        Button(
                            onClick = { onDownload(updateState.release) },
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NanoColors.Accent,
                                contentColor = Color.Black
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Update", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    is UpdateState.ReadyToInstall -> {
                        Button(
                            onClick = { onInstall(updateState.apkFile) },
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NanoColors.Accent,
                                contentColor = Color.Black
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Install", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    is UpdateState.Downloading -> {
                        TextButton(onClick = onCancel) {
                            Text("Cancel", fontSize = 12.sp, color = NanoColors.TextSecondary)
                        }
                    }
                    else -> Unit
                }
            }

            if (updateState is UpdateState.Downloading) {
                val pct = (updateState.progress * 100f).toInt().coerceIn(0, 100)
                val doneMb = updateState.bytesDownloaded / (1024f * 1024f)
                val totalMb = updateState.totalBytes / (1024f * 1024f)
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { updateState.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = NanoColors.Accent,
                    trackColor = NanoColors.CardElevated
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (totalMb > 0f) "%.1f / %.1f MB (%d%%)".format(doneMb, totalMb, pct) else "%.1f MB".format(doneMb),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = NanoColors.TextSecondary
                )
            } else if (updateState is UpdateState.Verifying) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = NanoColors.Accent
                    )
                    Text(
                        text = "Verifying APK SHA-256 checksum…",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun AppUpdatesCard(
    currentVersion: String,
    updateState: UpdateState,
    onCheckForUpdates: () -> Unit,
    onDownload: (ReleaseInfo) -> Unit,
    onCancel: () -> Unit,
    onInstall: (File) -> Unit
) {
    NanoCard(
        title = "App Updates",
        subtitle = "Installed version: v$currentVersion · GitHub Releases"
    ) {
        when (updateState) {
            is UpdateState.Idle -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Check GitHub for newer NanoVoice builds",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = onCheckForUpdates,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, NanoColors.Border),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Check", fontSize = 12.sp, color = NanoColors.Accent)
                    }
                }
            }

            is UpdateState.Checking -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = NanoColors.Accent
                    )
                    Text(
                        text = "Checking GitHub Releases…",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                }
            }

            is UpdateState.UpToDate -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = NanoColors.Accent,
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = "Up to date (v${updateState.latestVersion})",
                            style = MaterialTheme.typography.bodyMedium,
                            color = NanoColors.Accent
                        )
                    }
                    TextButton(onClick = onCheckForUpdates) {
                        Text("Check again", fontSize = 12.sp, color = NanoColors.TextSecondary)
                    }
                }
            }

            is UpdateState.UpdateAvailable -> {
                val sizeMb = updateState.release.apkSizeBytes / (1024f * 1024f)
                val sizeLabel = if (sizeMb > 0.1f) " · %.1f MB".format(sizeMb) else ""
                Text(
                    text = "New version ${updateState.release.tagName} available$sizeLabel",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = NanoColors.Accent
                )
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = { onDownload(updateState.release) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NanoColors.Accent,
                        contentColor = Color.Black
                    ),
                    contentPadding = PaddingValues(vertical = 11.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Download & Update to ${updateState.release.tagName}", fontWeight = FontWeight.SemiBold)
                }
            }

            is UpdateState.Downloading -> {
                val pct = (updateState.progress * 100f).toInt().coerceIn(0, 100)
                val doneMb = updateState.bytesDownloaded / (1024f * 1024f)
                val totalMb = updateState.totalBytes / (1024f * 1024f)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Downloading ${updateState.release.tagName}…",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextPrimary
                    )
                    Text(
                        text = "$pct%",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = NanoColors.Accent
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { updateState.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = NanoColors.Accent,
                    trackColor = NanoColors.CardElevated
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (totalMb > 0f) "%.1f / %.1f MB".format(doneMb, totalMb) else "%.1f MB".format(doneMb),
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                    TextButton(onClick = onCancel) {
                        Text("Cancel", color = NanoColors.TextSecondary, fontSize = 12.sp)
                    }
                }
            }

            is UpdateState.Verifying -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = NanoColors.Accent
                    )
                    Text(
                        text = "Verifying SHA-256 signature…",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextPrimary
                    )
                }
            }

            is UpdateState.ReadyToInstall -> {
                Button(
                    onClick = { onInstall(updateState.apkFile) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NanoColors.Accent,
                        contentColor = Color.Black
                    ),
                    contentPadding = PaddingValues(vertical = 11.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Install ${updateState.release.tagName}", fontWeight = FontWeight.SemiBold)
                }
            }

            is UpdateState.Error -> {
                Text(
                    text = updateState.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = NanoColors.Danger
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        val rel = updateState.release
                        if (rel != null) onDownload(rel) else onCheckForUpdates()
                    },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.5f))
                ) {
                    Text(
                        text = if (updateState.release != null) "Retry Download" else "Retry Check",
                        fontSize = 12.sp,
                        color = NanoColors.Accent
                    )
                }
            }
        }
    }
}
