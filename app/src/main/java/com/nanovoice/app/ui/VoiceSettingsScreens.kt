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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nanovoice.app.R
import com.nanovoice.app.asr.EngineState
import com.nanovoice.app.asr.VocabReplacementEntry
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.data.LanguageOption
import com.nanovoice.app.data.ModelSpec
import com.nanovoice.app.data.TranscriptMode
import com.nanovoice.app.download.DownloadState
import com.nanovoice.app.ui.theme.NanoColors
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

@Composable
internal fun VoiceSettingsScreen(
    settings: AppSettings,
    vocabRuleCount: Int,
    onBack: () -> Unit,
    onToggleLiveStreaming: (Boolean) -> Unit,
    onTogglePauseMediaOnDictation: (Boolean) -> Unit,
    onToggleVoiceCommands: (Boolean) -> Unit,
    onToggleVocabBiasing: (Boolean) -> Unit,
    onToggleNormalizeNumbers: (Boolean) -> Unit,
    onSelectMode: (TranscriptMode) -> Unit,
    onOpenLanguagePicker: () -> Unit,
    onOpenVocabularyManager: () -> Unit
) {
    NanoSubScreenScaffold(title = NanoRoute.Voice.title, onBack = onBack) {
        Column {
            SectionHeader("Dictation")
            NanoSectionCard {
                ToggleRow(
                    title = "Live transcription",
                    subtitle = "Words appear as you speak",
                    checked = settings.liveStreamingDictation,
                    onCheckedChange = onToggleLiveStreaming
                )

                NanoInsetDivider()

                ToggleRow(
                    title = "Pause media while dictating",
                    subtitle = "Pause music or videos when mic starts and resume after",
                    checked = settings.pauseMediaOnDictation,
                    onCheckedChange = onTogglePauseMediaOnDictation
                )

                NanoInsetDivider()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Text(
                        text = "Output mode",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = NanoColors.TextPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Clean removes filler words",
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
                }

                NanoInsetDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenLanguagePicker() }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Language",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = NanoColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = settings.language.displayName,
                            style = MaterialTheme.typography.bodySmall,
                            color = NanoColors.TextSecondary
                        )
                    }
                    Text(
                        text = settings.language.shortLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = NanoColors.Accent
                    )
                }
            }
        }

        Column {
            SectionHeader("Commands & vocabulary")
            NanoSectionCard {
                ToggleRow(
                    title = "Voice editing commands",
                    subtitle = "Say \u201Cnew line\u201D, \u201Cnew paragraph\u201D, \u201Cscratch that\u201D, \u201Cdelete last word\u201D, or \u201Cbullet point\u201D",
                    checked = settings.voiceCommandsEnabled,
                    onCheckedChange = onToggleVoiceCommands
                )

                NanoInsetDivider()

                ToggleRow(
                    title = "Personal vocabulary biasing",
                    subtitle = "Fix tech & Hinglish names automatically using custom rules + learned words",
                    checked = settings.vocabBiasingEnabled,
                    onCheckedChange = onToggleVocabBiasing
                )

                NanoInsetDivider()

                ToggleRow(
                    title = "Convert spoken numbers to digits",
                    subtitle = "e.g. \u2018nine three five one\u2019 \u2192 9351",
                    checked = settings.normalizeNumbers,
                    onCheckedChange = onToggleNormalizeNumbers
                )

                NanoInsetDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenVocabularyManager() }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Pronunciations & fixes",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = NanoColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "$vocabRuleCount rules · Add, edit, or delete",
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = NanoColors.TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Manage",
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
                        color = NanoColors.Accent
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeechModelScreen(
    settings: AppSettings,
    downloadState: DownloadState,
    engineState: EngineState,
    testState: TestDictationUiState,
    amplitude: StateFlow<Float>,
    canTest: Boolean,
    onBack: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onVerify: () -> Unit,
    onRequestDelete: () -> Unit,
    onSelectIdleTimeout: (Int) -> Unit,
    onUnloadNow: () -> Unit,
    onToggleRecord: () -> Unit
) {
    val totalMb = ModelSpec.TOTAL_BYTES / (1024f * 1024f)

    NanoSubScreenScaffold(title = NanoRoute.SpeechModel.title, onBack = onBack) {
        Column {
            SectionHeader("Model")
            NanoPaddedCard {
                Text(
                    text = "Cohere Transcribe 2 Nano",
                    style = MaterialTheme.typography.titleMedium,
                    color = NanoColors.TextPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "On-device INT4 · %.0f MB".format(totalMb),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = NanoColors.TextSecondary
                )
                Spacer(modifier = Modifier.height(14.dp))

                when (downloadState) {
                    is DownloadState.NotDownloaded -> {
                        val hasPartial = downloadState.partialBytes > 0L
                        val partialMb = downloadState.partialBytes / (1024f * 1024f)
                        if (hasPartial) {
                            Text(
                                text = "Paused at %.1f / %.1f MB".format(partialMb, totalMb),
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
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
                                imageVector = ImageVector.vectorResource(R.drawable.ic_ui_download),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (hasPartial) "Resume download" else "Download model (%.0f MB)".format(totalMb),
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
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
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
                                    text = "Verifying checksums…",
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
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(NanoColors.Accent)
                                )
                                Text(
                                    text = "Verified on device",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = NanoColors.TextPrimary,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            TextButton(onClick = onVerify) {
                                Text("Verify", color = NanoColors.Accent, fontSize = 13.sp)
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
                            Text("Resume download", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        Column {
            SectionHeader("Memory")
            NanoSectionCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Text(
                        text = "Free memory when idle",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = NanoColors.TextPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Unload model after inactivity",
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
                                    color = if (selected) NanoColors.Accent else NanoColors.TextSecondary
                                )
                            }
                        }
                    }
                }

                NanoInsetDivider()

                val (statusTitle, statusDesc, canUnload) = when {
                    downloadState !is DownloadState.Ready ->
                        Triple("Not loaded", "Download model above to run voice input", false)
                    engineState == EngineState.UNLOADED ->
                        Triple("Idle · 0 MB", "Loads on demand when you tap the mic", false)
                    engineState == EngineState.LOADING ->
                        Triple("Loading model…", "Preparing speech recognizer", false)
                    engineState == EngineState.TRANSCRIBING ->
                        Triple("Transcribing…", "Processing speech on device", false)
                    else ->
                        Triple("Loaded in memory", "Ready for instant dictation", true)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = statusTitle,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.Medium,
                            color = NanoColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = statusDesc,
                            style = MaterialTheme.typography.bodySmall,
                            color = NanoColors.TextSecondary
                        )
                    }
                    if (canUnload) {
                        Spacer(modifier = Modifier.width(12.dp))
                        OutlinedButton(
                            onClick = onUnloadNow,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, NanoColors.Border),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Unload", fontSize = 12.sp, color = NanoColors.TextPrimary)
                        }
                    }
                }
            }
        }

        Column {
            SectionHeader("Benchmark")
            BenchmarkVoiceCard(
                testState = testState,
                amplitude = amplitude,
                engineState = engineState,
                canTest = canTest,
                onToggleRecord = onToggleRecord
            )
        }

        if (downloadState is DownloadState.Ready) {
            Column {
                SectionHeader("Storage")
                NanoSectionCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onRequestDelete() }
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Delete model",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = NanoColors.Danger
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Free %.0f MB of local storage".format(totalMb),
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = NanoColors.TextSecondary
                            )
                        }
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_delete),
                            contentDescription = "Delete model",
                            tint = NanoColors.Danger,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BenchmarkVoiceCard(
    testState: TestDictationUiState,
    amplitude: StateFlow<Float>,
    engineState: EngineState,
    canTest: Boolean,
    onToggleRecord: () -> Unit
) {
    val context = LocalContext.current

    NanoPaddedCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            !canTest -> NanoColors.CardElevated
                            testState.isRecording -> NanoColors.Danger
                            testState.isTranscribing -> NanoColors.CardElevated
                            else -> NanoColors.Accent
                        }
                    )
                    .clickable(enabled = (canTest || testState.isRecording) && !testState.isTranscribing) {
                        onToggleRecord()
                    },
                contentAlignment = Alignment.Center
            ) {
                when {
                    testState.isTranscribing -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.5.dp,
                            color = NanoColors.Accent
                        )
                    }
                    testState.isRecording -> {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_stop),
                            contentDescription = "Stop recording",
                            tint = Color.Black,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    else -> {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_mic),
                            contentDescription = "Start benchmark",
                            tint = if (canTest) Color.Black else NanoColors.TextMuted,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                val label = when {
                    !canTest -> "Download model and grant mic access"
                    testState.isRecording -> {
                        val s = testState.elapsedMs / 1000L
                        "Listening · %d:%02d — tap to stop".format(s / 60, s % 60)
                    }
                    testState.isTranscribing -> {
                        if (engineState == EngineState.LOADING) "Loading model…" else "Transcribing…"
                    }
                    else -> "Tap mic and speak a sentence"
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = if (testState.isRecording) NanoColors.TextPrimary else NanoColors.TextSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))
                InlineLevelMeter(
                    amplitude = amplitude,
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
                                val copied = runCatching {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("NanoVoice Transcript", result.text))
                                }.isSuccess
                                val message = if (copied) "Copied transcript" else "Could not copy transcript"
                                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(R.drawable.ic_ui_content_copy),
                                contentDescription = "Copy transcript",
                                tint = NanoColors.TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    val rtf = if (result.audioDurationMs > 0L) {
                        result.inferenceMs.toFloat() / result.audioDurationMs.toFloat()
                    } else 0f
                    val metrics = buildList {
                        add("${result.inferenceMs} ms")
                        add("RTF %.2f".format(rtf))
                        add("%.1fs audio".format(result.audioDurationMs / 1000f))
                        if (result.modelLoadMs > 0L) add("load ${result.modelLoadMs} ms")
                    }.joinToString(" · ")
                    Text(
                        text = metrics,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = NanoColors.Accent
                    )
                }
            }
        }
    }
}

@Composable
private fun InlineLevelMeter(amplitude: StateFlow<Float>, active: Boolean) {
    val level by amplitude.collectAsStateWithLifecycle()
    val animated by animateFloatAsState(
        targetValue = if (active) level else 0f,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LanguagePickerSheet(
    selectedLanguage: LanguageOption,
    onDismiss: () -> Unit,
    onSelect: (LanguageOption) -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = NanoColors.Card,
        contentColor = NanoColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Text(
                text = "Language",
                style = MaterialTheme.typography.titleMedium,
                color = NanoColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Auto-detect supports all 14 speech languages.",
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
                    val selected = option == selectedLanguage
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) NanoColors.AccentSoft else Color.Transparent)
                            .clickable { onSelect(option) }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VocabularyManagerSheet(
    entries: List<VocabReplacementEntry>,
    onDismiss: () -> Unit,
    onSaveEntry: (spoken: String, replacement: String, editingId: Long?) -> Unit,
    onDeleteEntry: (Long) -> Unit,
    onResetDefaults: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var spokenInput by remember { mutableStateOf("") }
    var replacementInput by remember { mutableStateOf("") }
    var editingId by remember { mutableStateOf<Long?>(null) }

    val filtered = remember(entries, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            entries
        } else {
            entries.filter {
                it.spoken.lowercase().contains(q) || it.replacement.lowercase().contains(q)
            }
        }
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Pronunciations (${entries.size})",
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        color = NanoColors.TextPrimary
                    )
                    Text(
                        text = "Word-boundary safe fixes applied to dictation",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                }
                TextButton(onClick = onResetDefaults) {
                    Text("Restore defaults", color = NanoColors.Accent, fontSize = 12.sp)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = spokenInput,
                    onValueChange = { spokenInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("Spoken (e.g. tail scale)", color = NanoColors.TextMuted, fontSize = 12.sp) },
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
                OutlinedTextField(
                    value = replacementInput,
                    onValueChange = { replacementInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("Fix (e.g. Tailscale)", color = NanoColors.TextMuted, fontSize = 12.sp) },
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
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val canSave = spokenInput.trim().isNotEmpty() && replacementInput.trim().isNotEmpty()
                Button(
                    onClick = {
                        if (canSave) {
                            onSaveEntry(spokenInput.trim(), replacementInput.trim(), editingId)
                            spokenInput = ""
                            replacementInput = ""
                            editingId = null
                        }
                    },
                    enabled = canSave,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NanoColors.Accent,
                        contentColor = Color.Black,
                        disabledContainerColor = NanoColors.CardElevated,
                        disabledContentColor = NanoColors.TextMuted
                    ),
                    contentPadding = PaddingValues(vertical = 10.dp)
                ) {
                    Text(
                        text = if (editingId != null) "Save change" else "Add pronunciation rule",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }
                if (editingId != null) {
                    OutlinedButton(
                        onClick = {
                            editingId = null
                            spokenInput = ""
                            replacementInput = ""
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, NanoColors.Border),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text("Cancel", color = NanoColors.TextSecondary, fontSize = 13.sp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Search pronunciations…", color = NanoColors.TextMuted, fontSize = 13.sp) },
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
                        text = if (entries.isEmpty()) "No pronunciation rules yet." else "No matching rules.",
                        style = MaterialTheme.typography.bodySmall,
                        color = NanoColors.TextSecondary
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filtered, key = { "${it.id}:${it.spoken}" }) { entry ->
                        val isEditing = editingId != null && editingId == entry.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isEditing) NanoColors.AccentSoft else NanoColors.Background)
                                .border(
                                    1.dp,
                                    if (isEditing) NanoColors.Accent else NanoColors.Border,
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable {
                                    editingId = entry.id
                                    spokenInput = entry.spoken
                                    replacementInput = entry.replacement
                                }
                                .padding(start = 12.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = entry.spoken,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NanoColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "\u2192",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NanoColors.TextMuted
                                )
                                Text(
                                    text = entry.replacement,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = NanoColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (!entry.isDefault) {
                                    MetricPill(text = "Custom", highlight = true)
                                }
                            }
                            IconButton(
                                onClick = {
                                    if (editingId == entry.id) {
                                        editingId = null
                                        spokenInput = ""
                                        replacementInput = ""
                                    }
                                    onDeleteEntry(entry.id)
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = ImageVector.vectorResource(R.drawable.ic_close),
                                    contentDescription = "Delete ${entry.spoken}",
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
