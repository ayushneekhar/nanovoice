package com.nanovoice.app.ui

import com.nanovoice.app.asr.EngineState
import com.nanovoice.app.asr.TranscriptionResult
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.data.HapticStyle
import com.nanovoice.app.data.KeyboardAlignment
import com.nanovoice.app.data.ModelSpec
import com.nanovoice.app.download.DownloadState
import com.nanovoice.app.update.ReleaseInfo
import com.nanovoice.app.update.UpdateState
import kotlin.math.roundToInt

enum class NanoRoute(val title: String) {
    Home("NanoVoice"),
    Typing("Typing"),
    LayoutAndFeel("Layout & Feel"),
    Voice("Voice"),
    SpeechModel("Speech Model"),
    About("About")
}

data class EssentialSetupProgress(
    val completedCount: Int,
    val totalCount: Int,
    val missingItems: List<String>
) {
    val isComplete: Boolean
        get() = completedCount >= totalCount

    val fraction: Float
        get() = if (totalCount > 0) (completedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f) else 1f
}

sealed class HomeStatusCardState {
    data class SetupIncomplete(val progress: EssentialSetupProgress) : HomeStatusCardState()
    data class UpdatePending(val release: ReleaseInfo, val updateState: UpdateState) : HomeStatusCardState()
    data class Ready(val summaryLine: String) : HomeStatusCardState()
}

object NanoSettingsSummaries {

    /**
     * Evaluates the 4 essential one-time setup items:
     * 1. Microphone permission
     * 2. NanoVoice enabled in system keyboard settings
     * 3. NanoVoice selected as active keyboard
     * 4. Offline Cohere Transcribe 2 Nano model downloaded & verified
     */
    fun computeEssentialSetup(
        status: SetupStatus,
        downloadState: DownloadState
    ): EssentialSetupProgress {
        val missing = mutableListOf<String>()
        if (!status.hasMicPermission) missing += "Microphone"
        if (!status.isImeEnabled) missing += "Enable keyboard"
        if (!status.isImeSelected) missing += "Select keyboard"
        if (downloadState !is DownloadState.Ready) missing += "Speech model"
        val total = 4
        val completed = (total - missing.size).coerceIn(0, total)
        return EssentialSetupProgress(
            completedCount = completed,
            totalCount = total,
            missingItems = missing
        )
    }

    /**
     * Strict 3-tier priority for the single smart Status Card at the top of Home:
     * 1. Setup incomplete
     * 2. Update available / downloading / verifying / ready to install
     * 3. Ready (default) with tabular-nums runtime metrics
     */
    fun resolveHomeStatusCard(
        status: SetupStatus,
        downloadState: DownloadState,
        engineState: EngineState,
        updateState: UpdateState,
        lastResult: TranscriptionResult?
    ): HomeStatusCardState {
        val setup = computeEssentialSetup(status, downloadState)
        if (!setup.isComplete) {
            return HomeStatusCardState.SetupIncomplete(setup)
        }

        val pendingRelease = when (updateState) {
            is UpdateState.UpdateAvailable -> updateState.release
            is UpdateState.Downloading -> updateState.release
            is UpdateState.Verifying -> updateState.release
            is UpdateState.ReadyToInstall -> updateState.release
            else -> null
        }
        if (pendingRelease != null) {
            return HomeStatusCardState.UpdatePending(pendingRelease, updateState)
        }

        val modelMb = (ModelSpec.TOTAL_BYTES / (1024f * 1024f)).roundToInt()
        val ramLabel = when (engineState) {
            EngineState.UNLOADED -> "Idle 0 MB"
            EngineState.LOADING -> "Loading"
            EngineState.READY -> "In RAM"
            EngineState.TRANSCRIBING -> "Transcribing"
        }
        val parts = mutableListOf("Model $modelMb MB", ramLabel)
        if (lastResult != null && lastResult.audioDurationMs > 0L) {
            val rtf = lastResult.inferenceMs.toFloat() / lastResult.audioDurationMs.toFloat()
            parts += "RTF %.2f".format(rtf)
        }
        return HomeStatusCardState.Ready(parts.joinToString(" · "))
    }

    fun typingSummary(settings: AppSettings): String {
        val parts = mutableListOf<String>()
        if (settings.autocorrectEnabled) parts += "Autocorrect"
        if (settings.swipeToTypeEnabled) parts += "Swipe"
        if (settings.hinglishEnabled) parts += "Hinglish"
        if (parts.size < 3 && settings.predictionsEnabled) parts += "Predictions"
        return if (parts.isEmpty()) "All off" else parts.take(3).joinToString(" · ")
    }

    fun layoutAndFeelSummary(settings: AppSettings): String {
        val parts = mutableListOf("${settings.keyboardHeightPercent}% height")
        if (settings.hapticEnabled) {
            parts += settings.hapticStyle.label
        } else {
            parts += "Haptics off"
        }
        if (settings.showNumberRow) {
            parts += "Numbers"
        }
        return parts.joinToString(" · ")
    }

    fun voiceSummary(settings: AppSettings): String {
        val mode = if (settings.liveStreamingDictation) "Live" else "On stop"
        return "$mode · ${settings.transcriptMode.label} · ${settings.language.shortLabel}"
    }

    fun speechModelSummary(downloadState: DownloadState): String {
        val modelMb = (ModelSpec.TOTAL_BYTES / (1024f * 1024f)).roundToInt()
        return when (downloadState) {
            is DownloadState.Ready -> "Ready · $modelMb MB"
            is DownloadState.Downloading -> {
                val pct = (downloadState.progress * 100f).toInt().coerceIn(0, 100)
                "Downloading $pct%"
            }
            is DownloadState.Verifying -> "Verifying…"
            is DownloadState.Error -> "Download failed"
            is DownloadState.NotDownloaded ->
                if (downloadState.partialBytes > 0L) "Paused" else "Not downloaded"
        }
    }

    fun aboutSummary(currentVersion: String, status: SetupStatus, updateState: UpdateState): String {
        val suffix = when (updateState) {
            is UpdateState.UpdateAvailable -> "${updateState.release.tagName} available"
            is UpdateState.ReadyToInstall -> "Ready to install"
            is UpdateState.Downloading -> "Downloading update"
            else -> setupChecklistSummary(status)
        }
        return "v$currentVersion · $suffix"
    }

    fun setupChecklistSummary(status: SetupStatus): String {
        val itemsDone = listOf(
            status.hasMicPermission,
            status.hasPhotosPermission,
            status.isImeEnabled && status.isImeSelected,
            status.isRecognitionServiceSelected
        ).count { it }
        val remaining = 4 - itemsDone
        return if (remaining <= 0) "All set" else "$remaining remaining"
    }

    fun isKeyboardSizeCustomized(settings: AppSettings): Boolean {
        return settings.keyboardHeightPercent != AppSettings.DEFAULT_KEYBOARD_HEIGHT_PERCENT ||
            settings.keyboardWidthPercent != AppSettings.DEFAULT_KEYBOARD_WIDTH_PERCENT ||
            settings.keyboardAlignment != KeyboardAlignment.CENTER
    }

    fun hapticStyleSummary(style: HapticStyle): String = when (style) {
        HapticStyle.SHARP_CLICK -> "Crisp mechanical key click"
        HapticStyle.CRISP_TICK -> "Light quick tap tick"
        HapticStyle.HEAVY_CLICK -> "Firm heavy key press"
        HapticStyle.SYSTEM_KEY_TAP -> "Default Android keyboard tap"
        HapticStyle.ULTRA_SHORT_PULSE -> "Short high-intensity pulse"
    }
}
