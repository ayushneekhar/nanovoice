package com.nanovoice.app.ime.tiles

import android.app.StatusBarManager
import android.service.quicksettings.Tile
import com.nanovoice.app.ui.BankingCompatibilityHelper

/**
 * Pure-Kotlin descriptor of an enabled Android Input Method, decoupled from
 * `android.view.inputmethod.InputMethodInfo` so tile state resolution can be tested on JVM.
 */
data class EnabledImeDescriptor(
    val id: String,
    val packageName: String,
    val label: String
)

/**
 * Resolved visual state for an Android Quick Settings tile.
 */
data class QuickSettingsTileUiState(
    val state: Int,
    val subtitle: String
)

/**
 * Pure-Kotlin helpers for resolving Quick Settings tile state, subtitles, and
 * `StatusBarManager.requestAddTileService` feedback messages.
 */
object QuickSettingsTileStateResolver {

    const val SUBTITLE_NANOVOICE = "NanoVoice"
    const val SUBTITLE_OTHER = "Other"
    const val SUBTITLE_BANKING_PAUSED = "NanoVoice paused"
    const val SUBTITLE_BANKING_READY = "Tap to pause IME"

    /**
     * Extracts the package name from a flattened IME ID (`pkg/class` or `pkg/.sub.Class`)
     * as stored in `Settings.Secure.DEFAULT_INPUT_METHOD`.
     */
    fun extractImePackageName(imeId: String?): String? {
        if (imeId.isNullOrBlank()) return null
        val trimmed = imeId.trim()
        val slashIdx = trimmed.indexOf('/')
        if (slashIdx <= 0) return null
        val pkg = trimmed.substring(0, slashIdx).trim()
        return pkg.ifEmpty { null }
    }

    /**
     * Resolves the state and subtitle for [SwitchKeyboardTileService].
     *
     * - State is [Tile.STATE_ACTIVE] when [ownPackageName] is the current default IME,
     *   otherwise [Tile.STATE_INACTIVE].
     * - Subtitle is the active keyboard's display label from [enabledImes], falling back to
     *   `"NanoVoice"` when NanoVoice is active or `"Other"` otherwise.
     */
    fun resolveSwitchKeyboardTileState(
        defaultInputMethodId: String?,
        enabledImes: List<EnabledImeDescriptor>,
        ownPackageName: String
    ): QuickSettingsTileUiState {
        val normalizedDefaultId = defaultInputMethodId?.trim().orEmpty()
        val defaultPkg = extractImePackageName(normalizedDefaultId)
        val isNanoVoiceActive = defaultPkg != null && defaultPkg == ownPackageName

        val matchedIme = when {
            normalizedDefaultId.isNotEmpty() -> {
                enabledImes.firstOrNull { it.id == normalizedDefaultId }
                    ?: defaultPkg?.let { pkg -> enabledImes.firstOrNull { it.packageName == pkg } }
            }
            else -> null
        }

        val resolvedLabel = matchedIme?.label?.trim().orEmpty()
        val subtitle = when {
            resolvedLabel.isNotEmpty() -> resolvedLabel
            isNanoVoiceActive -> SUBTITLE_NANOVOICE
            else -> SUBTITLE_OTHER
        }

        return QuickSettingsTileUiState(
            state = if (isNanoVoiceActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE,
            subtitle = subtitle
        )
    }

    /**
     * Resolves the state and subtitle for [BankingModeTileService] from
     * `PackageManager.getComponentEnabledSetting` for `NanoVoiceImeService`.
     *
     * - When `NanoVoiceImeService` is disabled (paused for banking apps):
     *   [Tile.STATE_ACTIVE] with subtitle `"NanoVoice paused"`.
     * - When `NanoVoiceImeService` is enabled:
     *   [Tile.STATE_INACTIVE] with subtitle `"Tap to pause IME"`.
     */
    fun resolveBankingModeTileState(
        imeComponentEnabledSetting: Int,
        defaultEnabledInManifest: Boolean = true
    ): QuickSettingsTileUiState {
        val isImeEnabled = BankingCompatibilityHelper.isComponentEnabled(
            componentEnabledSetting = imeComponentEnabledSetting,
            defaultEnabledInManifest = defaultEnabledInManifest
        )
        return if (!isImeEnabled) {
            QuickSettingsTileUiState(
                state = Tile.STATE_ACTIVE,
                subtitle = SUBTITLE_BANKING_PAUSED
            )
        } else {
            QuickSettingsTileUiState(
                state = Tile.STATE_INACTIVE,
                subtitle = SUBTITLE_BANKING_READY
            )
        }
    }

    /**
     * Maps Android 13+ `StatusBarManager.requestAddTileService` callback result codes
     * to a concise user-facing Toast message (or `null` when the user simply dismissed).
     */
    fun formatAddTileResultMessage(tileLabel: String, resultCode: Int): String? = when (resultCode) {
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
            "$tileLabel tile added to Quick Settings"
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
            "$tileLabel tile is already in Quick Settings"
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED ->
            null
        else ->
            "Could not add $tileLabel tile — add it from Quick Settings edit menu"
    }
}
