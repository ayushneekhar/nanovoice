package com.nanovoice.app.ime.tiles

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.TileService
import com.nanovoice.app.R
import com.nanovoice.app.ui.BankingCompatibilityHelper

/**
 * Quick Settings Tile: **Banking mode**.
 *
 * - Tap when NanoVoice is enabled: immediately disables `NanoVoiceImeService` so Android
 *   falls back to the system keyboard (e.g. Samsung Keyboard / Gboard) for banking apps
 *   like HSBC, and marks the tile active (`"NanoVoice paused"`).
 * - Tap when NanoVoice is paused: re-enables `NanoVoiceImeService`, marks the tile inactive,
 *   and opens Android's Input Method Settings so the user can tick NanoVoice back on in 1 tap.
 */
class BankingModeTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()
    }

    override fun onClick() {
        super.onClick()
        val isCurrentlyEnabled = BankingCompatibilityHelper.isImeComponentEnabled(this)
        if (isCurrentlyEnabled) {
            BankingCompatibilityHelper.setImeComponentPaused(this, paused = true)
            updateTileState()
        } else {
            BankingCompatibilityHelper.setImeComponentPaused(this, paused = false)
            updateTileState()
            val imeSettingsIntent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivityAndCollapseCompat(imeSettingsIntent)
        }
    }

    private fun updateTileState() {
        val tile = qsTile ?: return
        val enabledSetting = BankingCompatibilityHelper.getImeComponentEnabledSetting(this)
        val resolved = QuickSettingsTileStateResolver.resolveBankingModeTileState(
            imeComponentEnabledSetting = enabledSetting,
            defaultEnabledInManifest = true
        )

        tile.state = resolved.state
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = resolved.subtitle
        }
        tile.contentDescription = "${getString(R.string.qs_tile_banking_mode_label)}, ${resolved.subtitle}"
        tile.updateTile()
    }

    private fun startActivityAndCollapseCompat(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                REQUEST_CODE_IME_SETTINGS,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        private const val REQUEST_CODE_IME_SETTINGS = 27202

        fun requestTileUpdate(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, BankingModeTileService::class.java)
                )
            }
        }
    }
}
