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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanovoice.app.R
import com.nanovoice.app.asr.EngineState
import com.nanovoice.app.asr.TranscriptionResult
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.download.DownloadState
import com.nanovoice.app.ui.theme.NanoColors
import com.nanovoice.app.update.ReleaseInfo
import com.nanovoice.app.update.UpdateState
import java.io.File

@Composable
internal fun HomeScreen(
    settings: AppSettings,
    setupStatus: SetupStatus,
    downloadState: DownloadState,
    engineState: EngineState,
    updateState: UpdateState,
    lastBenchmarkResult: TranscriptionResult?,
    currentVersion: String,
    sandboxText: String,
    onSandboxTextChange: (String) -> Unit,
    onClearSandbox: () -> Unit,
    onNavigate: (NanoRoute) -> Unit,
    onDownloadUpdate: (ReleaseInfo) -> Unit,
    onInstallApk: (File) -> Unit,
    onResumeKeyboard: () -> Unit
) {
    val scrollState = rememberScrollState()
    val statusCardState = NanoSettingsSummaries.resolveHomeStatusCard(
        status = setupStatus,
        downloadState = downloadState,
        engineState = engineState,
        updateState = updateState,
        lastResult = lastBenchmarkResult
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NanoColors.Background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        if (scrollState.value > 0) {
            HorizontalDivider(thickness = 1.dp, color = NanoColors.Border)
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            Text(
                text = "NanoVoice",
                style = MaterialTheme.typography.headlineMedium,
                color = NanoColors.TextPrimary
            )

            if (setupStatus.isImeComponentPaused) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = NanoColors.Card,
                    border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.65f))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Banking mode active · Keyboard paused",
                            style = MaterialTheme.typography.titleMedium,
                            color = NanoColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "NanoVoice keyboard is temporarily disabled so banking apps open cleanly.",
                            style = MaterialTheme.typography.bodySmall,
                            color = NanoColors.TextSecondary
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = onResumeKeyboard,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NanoColors.Accent,
                                contentColor = Color.Black
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = "Resume NanoVoice Keyboard",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            SmartStatusCard(
                state = statusCardState,
                onOpenSetup = { onNavigate(NanoRoute.About) },
                onOpenAbout = { onNavigate(NanoRoute.About) },
                onDownloadUpdate = onDownloadUpdate,
                onInstallApk = onInstallApk
            )

            // KEYBOARD
            Column {
                SectionHeader("Keyboard")
                NanoSectionCard {
                    HomeNavRow(
                        iconRes = R.drawable.ic_ui_keyboard,
                        title = "Typing",
                        subtitle = NanoSettingsSummaries.typingSummary(settings),
                        onClick = { onNavigate(NanoRoute.Typing) }
                    )
                    NanoInsetDivider(insetStart = 52.dp)
                    HomeNavRow(
                        iconRes = R.drawable.ic_resize,
                        title = "Layout & Feel",
                        subtitle = NanoSettingsSummaries.layoutAndFeelSummary(settings),
                        onClick = { onNavigate(NanoRoute.LayoutAndFeel) }
                    )
                }
            }

            // VOICE
            Column {
                SectionHeader("Voice")
                NanoSectionCard {
                    HomeNavRow(
                        iconRes = R.drawable.ic_mic,
                        title = "Voice",
                        subtitle = NanoSettingsSummaries.voiceSummary(settings),
                        onClick = { onNavigate(NanoRoute.Voice) }
                    )
                    NanoInsetDivider(insetStart = 52.dp)
                    HomeNavRow(
                        iconRes = R.drawable.ic_ui_memory,
                        title = "Speech Model",
                        subtitle = NanoSettingsSummaries.speechModelSummary(downloadState),
                        onClick = { onNavigate(NanoRoute.SpeechModel) }
                    )
                }
            }

            // SYSTEM
            Column {
                SectionHeader("System")
                NanoSectionCard {
                    HomeNavRow(
                        iconRes = R.drawable.ic_ui_verified_user,
                        title = "About",
                        subtitle = NanoSettingsSummaries.aboutSummary(
                            currentVersion = currentVersion,
                            status = setupStatus,
                            updateState = updateState
                        ),
                        onClick = { onNavigate(NanoRoute.About) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
        }

        DockedTryKeyboardBar(
            text = sandboxText,
            onTextChange = onSandboxTextChange,
            onClear = onClearSandbox
        )
    }
}

@Composable
private fun SmartStatusCard(
    state: HomeStatusCardState,
    onOpenSetup: () -> Unit,
    onOpenAbout: () -> Unit,
    onDownloadUpdate: (ReleaseInfo) -> Unit,
    onInstallApk: (File) -> Unit
) {
    when (state) {
        is HomeStatusCardState.SetupIncomplete -> {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = onOpenSetup),
                shape = RoundedCornerShape(16.dp),
                color = NanoColors.Card,
                border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.45f))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Finish setup · ${state.progress.completedCount} of ${state.progress.totalCount}",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                                color = NanoColors.TextPrimary
                            )
                            if (state.progress.missingItems.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = state.progress.missingItems.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NanoColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Button(
                            onClick = onOpenSetup,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NanoColors.Accent,
                                contentColor = Color.Black
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = "Set up",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    LinearProgressIndicator(
                        progress = { state.progress.fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(999.dp)),
                        color = NanoColors.Accent,
                        trackColor = NanoColors.CardElevated
                    )
                }
            }
        }

        is HomeStatusCardState.UpdatePending -> {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = onOpenAbout),
                shape = RoundedCornerShape(16.dp),
                color = NanoColors.Card,
                border = BorderStroke(1.dp, NanoColors.Accent.copy(alpha = 0.45f))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val title = when (state.updateState) {
                                is UpdateState.UpdateAvailable -> "${state.release.tagName} available"
                                is UpdateState.Downloading -> "Downloading ${state.release.tagName}"
                                is UpdateState.Verifying -> "Verifying ${state.release.tagName}"
                                is UpdateState.ReadyToInstall -> "${state.release.tagName} ready"
                                else -> "${state.release.tagName} available"
                            }
                            val subtitle = when (state.updateState) {
                                is UpdateState.Downloading -> {
                                    val pct = (state.updateState.progress * 100f).toInt().coerceIn(0, 100)
                                    "$pct% downloaded"
                                }
                                is UpdateState.Verifying -> "Checking package integrity"
                                is UpdateState.ReadyToInstall -> "Tap Install to apply update"
                                else -> "Tap to view release notes"
                            }
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                                color = NanoColors.TextPrimary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                                color = NanoColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        when (val us = state.updateState) {
                            is UpdateState.UpdateAvailable -> {
                                Button(
                                    onClick = { onDownloadUpdate(us.release) },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = NanoColors.Accent,
                                        contentColor = Color.Black
                                    ),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Text("Update", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            is UpdateState.ReadyToInstall -> {
                                Button(
                                    onClick = { onInstallApk(us.apkFile) },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = NanoColors.Accent,
                                        contentColor = Color.Black
                                    ),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Text("Install", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            else -> Unit
                        }
                    }

                    if (state.updateState is UpdateState.Downloading) {
                        Spacer(modifier = Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { state.updateState.progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(999.dp)),
                            color = NanoColors.Accent,
                            trackColor = NanoColors.CardElevated
                        )
                    }
                }
            }
        }

        is HomeStatusCardState.Ready -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = NanoColors.Card,
                border = BorderStroke(1.dp, NanoColors.Border)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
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
                            text = "Ready",
                            style = MaterialTheme.typography.titleMedium,
                            color = NanoColors.TextPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = state.summaryLine,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = NanoColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
