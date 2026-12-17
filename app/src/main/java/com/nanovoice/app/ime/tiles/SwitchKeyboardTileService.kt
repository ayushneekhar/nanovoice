package com.nanovoice.app.ime.tiles

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.TileService
import android.view.inputmethod.InputMethodManager
import com.nanovoice.app.R

/**
 * Quick Settings Tile: **Switch keyboard**.
 *
 * Shows the currently active keyboard name in its subtitle (active when NanoVoice is the
 * default IME, inactive otherwise) and opens Android's system keyboard picker via
 * [KeyboardPickerActivity] when tapped.
 */
class SwitchKeyboardTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, KeyboardPickerActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }
        startActivityAndCollapseCompat(intent)
    }

    private fun updateTileState() {
        val tile = qsTile ?: return
        val defaultIme = runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        }.getOrNull()

        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val enabledImes = runCatching {
            imm?.enabledInputMethodList.orEmpty().map { info ->
                EnabledImeDescriptor(
                    id = info.id,
                    packageName = info.packageName,
                    label = runCatching { info.loadLabel(packageManager)?.toString() }
                        .getOrNull()
                        .orEmpty()
                )
            }
        }.getOrDefault(emptyList())

        val resolved = QuickSettingsTileStateResolver.resolveSwitchKeyboardTileState(
            defaultInputMethodId = defaultIme,
            enabledImes = enabledImes,
            ownPackageName = packageName
        )

        tile.state = resolved.state
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = resolved.subtitle
        }
        tile.contentDescription = "${getString(R.string.qs_tile_switch_keyboard_label)}, ${resolved.subtitle}"
        tile.updateTile()
    }

    private fun startActivityAndCollapseCompat(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                REQUEST_CODE_KEYBOARD_PICKER,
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
        private const val REQUEST_CODE_KEYBOARD_PICKER = 27201

        fun requestTileUpdate(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, SwitchKeyboardTileService::class.java)
                )
            }
        }
    }
}
