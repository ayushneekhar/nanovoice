package com.nanovoice.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.nanovoice.app.ime.NanoVoiceImeService
import com.nanovoice.app.ime.tiles.BankingModeTileService
import com.nanovoice.app.ime.tiles.SwitchKeyboardTileService

/**
 * Helpers for Banking App Compatibility checks and `NanoVoiceImeService` component toggling:
 * - Interpreting `PackageManager.getComponentEnabledSetting(...)` cleanly
 * - Parsing Android's `Settings.Secure.ENABLED_NOTIFICATION_LISTENERS` colon-delimited list
 * - Reading & toggling `NanoVoiceImeService` enabled state while keeping Quick Settings tiles synced
 */
object BankingCompatibilityHelper {

    /**
     * Reads `PackageManager.getComponentEnabledSetting` for [NanoVoiceImeService].
     */
    fun getImeComponentEnabledSetting(context: Context): Int {
        val component = ComponentName(context, NanoVoiceImeService::class.java)
        return runCatching {
            context.packageManager.getComponentEnabledSetting(component)
        }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
    }

    /**
     * Returns `true` when [NanoVoiceImeService] component is currently enabled.
     */
    fun isImeComponentEnabled(context: Context): Boolean =
        isComponentEnabled(
            componentEnabledSetting = getImeComponentEnabledSetting(context),
            defaultEnabledInManifest = true
        )

    /**
     * Enables or disables [NanoVoiceImeService] component (`DONT_KILL_APP`) and requests
     * Quick Settings tiles to refresh their listening state.
     */
    fun setImeComponentPaused(context: Context, paused: Boolean) {
        val component = ComponentName(context, NanoVoiceImeService::class.java)
        val newState = if (paused) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        runCatching {
            context.packageManager.setComponentEnabledSetting(
                component,
                newState,
                PackageManager.DONT_KILL_APP
            )
        }
        BankingModeTileService.requestTileUpdate(context)
        SwitchKeyboardTileService.requestTileUpdate(context)
    }

    /**
     * Returns `true` if a manifest-enabled component is currently enabled based on the value
     * returned by `PackageManager.getComponentEnabledSetting`.
     *
     * Handles both `COMPONENT_ENABLED_STATE_DEFAULT` and `COMPONENT_ENABLED_STATE_ENABLED` as
     * enabled (when [defaultEnabledInManifest] is `true`), and treats all `DISABLED*` states as
     * disabled.
     */
    fun isComponentEnabled(
        componentEnabledSetting: Int,
        defaultEnabledInManifest: Boolean = true
    ): Boolean = when (componentEnabledSetting) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> false
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> defaultEnabledInManifest
        else -> defaultEnabledInManifest
    }

    /**
     * Parses `Settings.Secure.getString(cr, "enabled_notification_listeners")` to determine whether
     * Android Notification Access is currently granted for [packageName] (and optionally the
     * specific [serviceClassName]).
     *
     * Accepts both full (`pkg/pkg.sub.Class`) and shorthand (`pkg/.sub.Class`) flattened
     * `ComponentName` formats without matching sibling packages with shared prefixes.
     */
    fun isNotificationListenerEnabled(
        enabledListenersSetting: String?,
        packageName: String,
        serviceClassName: String? = null
    ): Boolean {
        if (enabledListenersSetting.isNullOrBlank() || packageName.isBlank()) return false
        val shortClassName = serviceClassName?.let { cls ->
            if (cls.startsWith("$packageName.")) cls.removePrefix(packageName) else null
        }
        val simpleClassSuffix = serviceClassName?.substringAfterLast('.')?.let { ".$it" }

        return enabledListenersSetting
            .split(':')
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .any { entry ->
                val slashIdx = entry.indexOf('/')
                if (slashIdx <= 0 || slashIdx >= entry.lastIndex) return@any false
                val pkg = entry.substring(0, slashIdx)
                if (pkg != packageName) return@any false
                if (serviceClassName.isNullOrBlank()) return@any true

                val cls = entry.substring(slashIdx + 1)
                cls == serviceClassName ||
                    (shortClassName != null && cls == shortClassName) ||
                    (simpleClassSuffix != null && cls.endsWith(simpleClassSuffix))
            }
    }
}
