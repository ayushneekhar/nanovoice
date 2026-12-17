package com.nanovoice.app.ui

import android.content.pm.PackageManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BankingCompatibilityHelperTest {

    @Test
    fun `isComponentEnabled interprets PackageManager component states cleanly`() {
        assertTrue(
            BankingCompatibilityHelper.isComponentEnabled(
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                defaultEnabledInManifest = true
            )
        )
        assertFalse(
            BankingCompatibilityHelper.isComponentEnabled(
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                defaultEnabledInManifest = false
            )
        )
        assertTrue(
            BankingCompatibilityHelper.isComponentEnabled(
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                defaultEnabledInManifest = false
            )
        )
        assertFalse(
            BankingCompatibilityHelper.isComponentEnabled(
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                defaultEnabledInManifest = true
            )
        )
        assertFalse(
            BankingCompatibilityHelper.isComponentEnabled(
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                defaultEnabledInManifest = true
            )
        )
        assertFalse(
            BankingCompatibilityHelper.isComponentEnabled(
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED,
                defaultEnabledInManifest = true
            )
        )
    }

    @Test
    fun `isNotificationListenerEnabled parses full, shorthand, multi-entry, and non-matching lists`() {
        val pkg = "com.nanovoice.app"
        val cls = "com.nanovoice.app.keyboard.clipboard.OtpNotificationListenerService"

        assertFalse(BankingCompatibilityHelper.isNotificationListenerEnabled(null, pkg, cls))
        assertFalse(BankingCompatibilityHelper.isNotificationListenerEnabled("", pkg, cls))
        assertFalse(BankingCompatibilityHelper.isNotificationListenerEnabled("   ", pkg, cls))

        // Full ComponentName format
        assertTrue(
            BankingCompatibilityHelper.isNotificationListenerEnabled(
                "com.other.app/.NotifService:$pkg/$cls",
                pkg,
                cls
            )
        )

        // Shorthand ComponentName format (pkg/.sub.Class)
        assertTrue(
            BankingCompatibilityHelper.isNotificationListenerEnabled(
                "$pkg/.keyboard.clipboard.OtpNotificationListenerService:com.android.systemui/.Listener",
                pkg,
                cls
            )
        )

        // Package-only match when serviceClassName is omitted
        assertTrue(
            BankingCompatibilityHelper.isNotificationListenerEnabled(
                "$pkg/.keyboard.clipboard.OtpNotificationListenerService",
                pkg
            )
        )

        // Must NOT match sibling packages with shared prefix
        assertFalse(
            BankingCompatibilityHelper.isNotificationListenerEnabled(
                "com.nanovoice.app.pro/$cls",
                pkg,
                cls
            )
        )

        // Must NOT match different service in same package when serviceClassName is specified
        assertFalse(
            BankingCompatibilityHelper.isNotificationListenerEnabled(
                "$pkg/.OtherService",
                pkg,
                cls
            )
        )
    }
}
