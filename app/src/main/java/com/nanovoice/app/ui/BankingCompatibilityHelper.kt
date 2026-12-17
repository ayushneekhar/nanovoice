package com.nanovoice.app.ui

import android.content.pm.PackageManager

/**
 * Pure-Kotlin helpers for Banking App Compatibility checks:
 * - Interpreting `PackageManager.getComponentEnabledSetting(...)` cleanly
 * - Parsing Android's `Settings.Secure.ENABLED_NOTIFICATION_LISTENERS` colon-delimited list
 */
object BankingCompatibilityHelper {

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
