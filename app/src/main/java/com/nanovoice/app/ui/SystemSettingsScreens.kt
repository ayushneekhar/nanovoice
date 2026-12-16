package com.nanovoice.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanovoice.app.R
import com.nanovoice.app.download.DownloadState
import com.nanovoice.app.training.TrainingLogRepository
import com.nanovoice.app.training.TrainingLogStats
import com.nanovoice.app.ui.theme.NanoColors
import com.nanovoice.app.update.ReleaseInfo
import com.nanovoice.app.update.UpdateState
import java.io.File

@Composable
internal fun AboutScreen(
    currentVersion: String,
    status: SetupStatus,
    downloadState: DownloadState,
    updateState: UpdateState,
    trainingLoggingEnabled: Boolean,
    trainingStats: TrainingLogStats,
    isExportingTrainingData: Boolean,
    onBack: () -> Unit,
    onRequestMic: () -> Unit,
    onRequestPhotos: () -> Unit,
    onRequestSms: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onOpenImeSettings: () -> Unit,
    onShowImePicker: () -> Unit,
    onOpenVoiceInputSettings: () -> Unit,
    onOpenSpeechModel: () -> Unit,
    onCheckForUpdates: () -> Unit,
    onDownloadUpdate: (ReleaseInfo) -> Unit,
    onCancelUpdate: () -> Unit,
    onInstallApk: (File) -> Unit,
    onToggleTrainingLogging: (Boolean) -> Unit,
    onExportTrainingData: () -> Unit,
    onRequestClearTrainingData: () -> Unit
) {
    val essentialSetup = NanoSettingsSummaries.computeEssentialSetup(status, downloadState)

    NanoSubScreenScaffold(title = NanoRoute.About.title, onBack = onBack) {
        if (!essentialSetup.isComplete) {
            SetupAndPermissionsSection(
                status = status,
                downloadState = downloadState,
                onRequestMic = onRequestMic,
                onRequestPhotos = onRequestPhotos,
                onRequestSms = onRequestSms,
                onOpenAppInfo = onOpenAppInfo,
                onOpenImeSettings = onOpenImeSettings,
                onShowImePicker = onShowImePicker,
                onOpenVoiceInputSettings = onOpenVoiceInputSettings,
                onOpenSpeechModel = onOpenSpeechModel
            )
        }

        VersionAndUpdatesSection(
            currentVersion = currentVersion,
            updateState = updateState,
            onCheckForUpdates = onCheckForUpdates,
            onDownloadUpdate = onDownloadUpdate,
            onCancelUpdate = onCancelUpdate,
            onInstallApk = onInstallApk
        )

        TrainingDataSection(
            enabled = trainingLoggingEnabled,
            stats = trainingStats,
            isExporting = isExportingTrainingData,
            onToggleEnabled = onToggleTrainingLogging,
            onExportZip = onExportTrainingData,
            onRequestClearAll = onRequestClearTrainingData
        )

        if (essentialSetup.isComplete) {
            SetupAndPermissionsSection(
                status = status,
                downloadState = downloadState,
                onRequestMic = onRequestMic,
                onRequestPhotos = onRequestPhotos,
                onRequestSms = onRequestSms,
                onOpenAppInfo = onOpenAppInfo,
                onOpenImeSettings = onOpenImeSettings,
                onShowImePicker = onShowImePicker,
                onOpenVoiceInputSettings = onOpenVoiceInputSettings,
                onOpenSpeechModel = onOpenSpeechModel
            )
        }

        LicensesSection()
    }
}

@Composable
private fun SetupAndPermissionsSection(
    status: SetupStatus,
    downloadState: DownloadState,
    onRequestMic: () -> Unit,
    onRequestPhotos: () -> Unit,
    onRequestSms: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onOpenImeSettings: () -> Unit,
    onShowImePicker: () -> Unit,
    onOpenVoiceInputSettings: () -> Unit,
    onOpenSpeechModel: () -> Unit
) {
    Column {
        SectionHeader("Setup & permissions")
        NanoSectionCard {
            if (downloadState !is DownloadState.Ready) {
                ChecklistRow(
                    icon = ImageVector.vectorResource(R.drawable.ic_ui_memory),
                    title = "Speech model",
                    subtitle = NanoSettingsSummaries.speechModelSummary(downloadState),
                    done = false,
                    actionLabel = if (downloadState is DownloadState.Downloading) "View" else "Set up",
                    onClick = onOpenSpeechModel
                )
                NanoInsetDivider(insetStart = 64.dp)
            }

            ChecklistRow(
                icon = ImageVector.vectorResource(R.drawable.ic_mic),
                title = "Microphone",
                subtitle = if (status.hasMicPermission) "Granted" else "Required for voice dictation",
                done = status.hasMicPermission,
                actionLabel = if (status.hasMicPermission) "Done" else "Grant",
                onClick = onRequestMic
            )
            NanoInsetDivider(insetStart = 64.dp)

            val imeDone = status.isImeEnabled && status.isImeSelected
            ChecklistRow(
                icon = ImageVector.vectorResource(R.drawable.ic_ui_keyboard),
                title = "Primary keyboard",
                subtitle = when {
                    !status.isImeEnabled -> "Enable in system keyboard settings"
                    !status.isImeSelected -> "Enabled · Tap Select to activate"
                    else -> "Active default keyboard"
                },
                done = imeDone,
                actionLabel = when {
                    !status.isImeEnabled -> "Enable"
                    !status.isImeSelected -> "Select"
                    else -> "Switch"
                },
                onClick = if (status.isImeEnabled) onShowImePicker else onOpenImeSettings
            )
            NanoInsetDivider(insetStart = 64.dp)

            ChecklistRow(
                icon = ImageVector.vectorResource(R.drawable.ic_ui_image),
                title = "Photos & screenshots",
                subtitle = if (status.hasPhotosPermission) {
                    "Granted · Capturing screenshots"
                } else {
                    "Optional for screenshot clipboard"
                },
                done = status.hasPhotosPermission,
                actionLabel = if (status.hasPhotosPermission) "Done" else "Grant",
                onClick = onRequestPhotos
            )
            NanoInsetDivider(insetStart = 64.dp)

            ChecklistRow(
                icon = ImageVector.vectorResource(R.drawable.ic_ui_content_copy),
                title = "SMS OTP detection",
                subtitle = if (status.hasSmsPermission) {
                    "Granted · Auto-detecting incoming SMS OTPs"
                } else {
                    "Optional · On Android 15+, unlock in App info → ⋮ → Allow restricted settings"
                },
                done = status.hasSmsPermission,
                actionLabel = if (status.hasSmsPermission) "Done" else "Grant",
                onClick = if (status.hasSmsPermission) onOpenAppInfo else onRequestSms
            )
            NanoInsetDivider(insetStart = 64.dp)

            ChecklistRow(
                icon = ImageVector.vectorResource(R.drawable.ic_ui_record_voice),
                title = "System voice input",
                subtitle = if (status.isRecognitionServiceSelected) {
                    "Active speech recognizer"
                } else {
                    "Optional for other apps"
                },
                done = status.isRecognitionServiceSelected,
                actionLabel = if (status.isRecognitionServiceSelected) "Active" else "Configure",
                onClick = onOpenVoiceInputSettings
            )
        }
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
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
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
                imageVector = if (done) ImageVector.vectorResource(R.drawable.ic_ui_check_circle) else icon,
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
            Spacer(modifier = Modifier.height(2.dp))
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

@Composable
private fun VersionAndUpdatesSection(
    currentVersion: String,
    updateState: UpdateState,
    onCheckForUpdates: () -> Unit,
    onDownloadUpdate: (ReleaseInfo) -> Unit,
    onCancelUpdate: () -> Unit,
    onInstallApk: (File) -> Unit
) {
    val activeRelease: ReleaseInfo? = when (updateState) {
        is UpdateState.UpdateAvailable -> updateState.release
        is UpdateState.Downloading -> updateState.release
        is UpdateState.Verifying -> updateState.release
        is UpdateState.ReadyToInstall -> updateState.release
        is UpdateState.Error -> updateState.release
        else -> null
    }

    Column {
        SectionHeader("Updates")
        NanoPaddedCard {
            Text(
                text = "NanoVoice v$currentVersion",
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                color = NanoColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "GitHub Releases · arm64-v8a",
                style = MaterialTheme.typography.bodySmall,
                color = NanoColors.TextSecondary
            )
            Spacer(modifier = Modifier.height(14.dp))

            when (updateState) {
                is UpdateState.Idle -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Check for newer releases",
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
                            text = "Checking for updates…",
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
                                imageVector = ImageVector.vectorResource(R.drawable.ic_ui_check_circle),
                                contentDescription = null,
                                tint = NanoColors.Accent,
                                modifier = Modifier.size(17.dp)
                            )
                            Text(
                                text = "Up to date (v${updateState.latestVersion})",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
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
                        text = "${updateState.release.tagName} available$sizeLabel",
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Medium,
                        color = NanoColors.Accent
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { onDownloadUpdate(updateState.release) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NanoColors.Accent,
                            contentColor = Color.Black
                        ),
                        contentPadding = PaddingValues(vertical = 11.dp)
                    ) {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_ui_system_update),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Download ${updateState.release.tagName}", fontWeight = FontWeight.SemiBold)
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
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = NanoColors.TextSecondary
                        )
                        TextButton(onClick = onCancelUpdate) {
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
                            text = "Verifying package checksum…",
                            style = MaterialTheme.typography.bodySmall,
                            color = NanoColors.TextPrimary
                        )
                    }
                }

                is UpdateState.ReadyToInstall -> {
                    Button(
                        onClick = { onInstallApk(updateState.apkFile) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NanoColors.Accent,
                            contentColor = Color.Black
                        ),
                        contentPadding = PaddingValues(vertical = 11.dp)
                    ) {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_ui_system_update),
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
                            if (rel != null) onDownloadUpdate(rel) else onCheckForUpdates()
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.5f))
                    ) {
                        Text(
                            text = if (updateState.release != null) "Retry download" else "Retry check",
                            fontSize = 12.sp,
                            color = NanoColors.Accent
                        )
                    }
                }
            }

            if (activeRelease != null && activeRelease.releaseNotes.isNotBlank()) {
                Spacer(modifier = Modifier.height(14.dp))
                NanoInsetDivider(insetStart = 0.dp)
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Release notes",
                    style = MaterialTheme.typography.labelMedium,
                    color = NanoColors.TextMuted
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = activeRelease.releaseNotes.trim(),
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                    color = NanoColors.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun TrainingDataSection(
    enabled: Boolean,
    stats: TrainingLogStats,
    isExporting: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onExportZip: () -> Unit,
    onRequestClearAll: () -> Unit
) {
    val capMb = TrainingLogRepository.DEFAULT_MAX_STORAGE_BYTES / (1024f * 1024f)
    val usedMb = stats.diskUsageMb
    val fillFraction = (usedMb / capMb).coerceIn(0f, 1f)
    val hasAnyData = stats.typingWordsLogged > 0 ||
        stats.voiceClipsCount > 0 ||
        stats.voiceMisunderstandingsCount > 0 ||
        stats.diskUsageBytes > 0L

    Column {
        SectionHeader("Fine-tuning training data")
        NanoSectionCard {
            ToggleRow(
                title = "Training Data Logging",
                subtitle = "On-device typing/typo + voice/ASR logs · skips passwords, OTPs, cards & secrets",
                checked = enabled,
                onCheckedChange = onToggleEnabled
            )

            NanoInsetDivider()

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TrainingStatTile(
                        label = "Typing words",
                        value = stats.typingWordsLogged.toString(),
                        modifier = Modifier.weight(1f)
                    )
                    TrainingStatTile(
                        label = "Typo / fix pairs",
                        value = stats.typoCorrectionPairs.toString(),
                        accent = stats.typoCorrectionPairs > 0,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TrainingStatTile(
                        label = "Voice clips",
                        value = "${stats.voiceClipsCount} · ${formatAudioDuration(stats.totalAudioDurationMs)}",
                        modifier = Modifier.weight(1f)
                    )
                    TrainingStatTile(
                        label = "ASR misunderstandings",
                        value = stats.voiceMisunderstandingsCount.toString(),
                        accent = stats.voiceMisunderstandingsCount > 0,
                        modifier = Modifier.weight(1f)
                    )
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Local disk usage",
                            style = MaterialTheme.typography.bodySmall,
                            color = NanoColors.TextSecondary
                        )
                        Text(
                            text = "%.2f / %.0f MB".format(usedMb, capMb),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = NanoColors.TextPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { fillFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(999.dp)),
                        color = NanoColors.Accent,
                        trackColor = NanoColors.CardElevated
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "/sdcard/Android/data/com.nanovoice.app/files/training_logs/",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        ),
                        color = NanoColors.TextMuted
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onExportZip,
                        enabled = hasAnyData && !isExporting,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NanoColors.Accent,
                            contentColor = Color.Black,
                            disabledContainerColor = NanoColors.CardElevated,
                            disabledContentColor = NanoColors.TextMuted
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        if (isExporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = Color.Black
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Zipping…", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        } else {
                            Text(
                                text = "Export Training Data (.zip)",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onRequestClearAll,
                        enabled = hasAnyData && !isExporting,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(
                            1.dp,
                            if (hasAnyData) NanoColors.Danger.copy(alpha = 0.55f) else NanoColors.Border
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = "Clear All",
                            fontSize = 12.sp,
                            color = if (hasAnyData) NanoColors.Danger else NanoColors.TextMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrainingStatTile(
    label: String,
    value: String,
    accent: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(NanoColors.CardElevated)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = if (accent) NanoColors.Accent else NanoColors.TextPrimary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = NanoColors.TextSecondary
        )
    }
}

private fun formatAudioDuration(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return if (mins > 0L) "${mins}m ${secs}s" else "${secs}s"
}

@Composable
private fun LicensesSection() {
    Column {
        SectionHeader("Licenses")
        NanoSectionCard {
            LicenseRow(
                title = "Cohere Transcribe 2.0 Nano",
                subtitle = "On-device multilingual speech recognition model"
            )
            NanoInsetDivider()
            LicenseRow(
                title = "ONNX Runtime",
                subtitle = "MIT License · Microsoft Corporation"
            )
            NanoInsetDivider()
            LicenseRow(
                title = "AndroidX & Jetpack Compose",
                subtitle = "Apache License 2.0 · Google LLC"
            )
            NanoInsetDivider()
            LicenseRow(
                title = "OkHttp & Gson",
                subtitle = "Apache License 2.0 · Square & Google"
            )
        }
    }
}

@Composable
private fun LicenseRow(
    title: String,
    subtitle: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = NanoColors.TextPrimary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = NanoColors.TextSecondary
        )
    }
}
