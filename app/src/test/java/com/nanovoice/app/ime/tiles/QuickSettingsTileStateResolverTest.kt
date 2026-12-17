package com.nanovoice.app.ime.tiles

import android.app.StatusBarManager
import android.content.pm.PackageManager
import android.service.quicksettings.Tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickSettingsTileStateResolverTest {

    private val ownPkg = "com.nanovoice.app"

    private val sampleImes = listOf(
        EnabledImeDescriptor(
            id = "com.nanovoice.app/.ime.NanoVoiceImeService",
            packageName = "com.nanovoice.app",
            label = "NanoVoice"
        ),
        EnabledImeDescriptor(
            id = "com.samsung.android.honeyboard/.service.HoneyBoardService",
            packageName = "com.samsung.android.honeyboard",
            label = "Samsung Keyboard"
        ),
        EnabledImeDescriptor(
            id = "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME",
            packageName = "com.google.android.inputmethod.latin",
            label = "Gboard"
        )
    )

    @Test
    fun `extractImePackageName handles full, shorthand, and malformed IDs`() {
        assertEquals(
            "com.nanovoice.app",
            QuickSettingsTileStateResolver.extractImePackageName("com.nanovoice.app/.ime.NanoVoiceImeService")
        )
        assertEquals(
            "com.google.android.inputmethod.latin",
            QuickSettingsTileStateResolver.extractImePackageName(
                "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"
            )
        )
        assertNull(QuickSettingsTileStateResolver.extractImePackageName(null))
        assertNull(QuickSettingsTileStateResolver.extractImePackageName(""))
        assertNull(QuickSettingsTileStateResolver.extractImePackageName("   "))
        assertNull(QuickSettingsTileStateResolver.extractImePackageName("no_slash_here"))
        assertNull(QuickSettingsTileStateResolver.extractImePackageName("/.OnlyClass"))
    }

    @Test
    fun `resolveSwitchKeyboardTileState marks tile active when NanoVoice is default IME`() {
        val state = QuickSettingsTileStateResolver.resolveSwitchKeyboardTileState(
            defaultInputMethodId = "com.nanovoice.app/.ime.NanoVoiceImeService",
            enabledImes = sampleImes,
            ownPackageName = ownPkg
        )

        assertEquals(Tile.STATE_ACTIVE, state.state)
        assertEquals("NanoVoice", state.subtitle)
    }

    @Test
    fun `resolveSwitchKeyboardTileState marks tile inactive with active keyboard label when another IME is default`() {
        val state = QuickSettingsTileStateResolver.resolveSwitchKeyboardTileState(
            defaultInputMethodId = "com.samsung.android.honeyboard/.service.HoneyBoardService",
            enabledImes = sampleImes,
            ownPackageName = ownPkg
        )

        assertEquals(Tile.STATE_INACTIVE, state.state)
        assertEquals("Samsung Keyboard", state.subtitle)
    }

    @Test
    fun `resolveSwitchKeyboardTileState matches by package when full vs shorthand class format differs`() {
        val state = QuickSettingsTileStateResolver.resolveSwitchKeyboardTileState(
            defaultInputMethodId = "com.google.android.inputmethod.latin/.LatinIME",
            enabledImes = sampleImes,
            ownPackageName = ownPkg
        )

        assertEquals(Tile.STATE_INACTIVE, state.state)
        assertEquals("Gboard", state.subtitle)
    }

    @Test
    fun `resolveSwitchKeyboardTileState falls back cleanly when IME list is empty or default is missing`() {
        val nanoVoiceFallback = QuickSettingsTileStateResolver.resolveSwitchKeyboardTileState(
            defaultInputMethodId = "com.nanovoice.app/.ime.NanoVoiceImeService",
            enabledImes = emptyList(),
            ownPackageName = ownPkg
        )
        assertEquals(Tile.STATE_ACTIVE, nanoVoiceFallback.state)
        assertEquals(QuickSettingsTileStateResolver.SUBTITLE_NANOVOICE, nanoVoiceFallback.subtitle)

        val otherFallback = QuickSettingsTileStateResolver.resolveSwitchKeyboardTileState(
            defaultInputMethodId = "com.thirdparty.ime/.Ime",
            enabledImes = emptyList(),
            ownPackageName = ownPkg
        )
        assertEquals(Tile.STATE_INACTIVE, otherFallback.state)
        assertEquals(QuickSettingsTileStateResolver.SUBTITLE_OTHER, otherFallback.subtitle)

        val nullDefault = QuickSettingsTileStateResolver.resolveSwitchKeyboardTileState(
            defaultInputMethodId = null,
            enabledImes = sampleImes,
            ownPackageName = ownPkg
        )
        assertEquals(Tile.STATE_INACTIVE, nullDefault.state)
        assertEquals(QuickSettingsTileStateResolver.SUBTITLE_OTHER, nullDefault.subtitle)
    }

    @Test
    fun `resolveSwitchKeyboardTileState does not confuse sibling package prefix with NanoVoice`() {
        val state = QuickSettingsTileStateResolver.resolveSwitchKeyboardTileState(
            defaultInputMethodId = "com.nanovoice.app.pro/.ime.NanoVoiceImeService",
            enabledImes = emptyList(),
            ownPackageName = ownPkg
        )
        assertEquals(Tile.STATE_INACTIVE, state.state)
        assertEquals(QuickSettingsTileStateResolver.SUBTITLE_OTHER, state.subtitle)
    }

    @Test
    fun `resolveBankingModeTileState reflects paused and active NanoVoice IME component states`() {
        val enabledDefault = QuickSettingsTileStateResolver.resolveBankingModeTileState(
            imeComponentEnabledSetting = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        )
        assertEquals(Tile.STATE_INACTIVE, enabledDefault.state)
        assertEquals(QuickSettingsTileStateResolver.SUBTITLE_BANKING_READY, enabledDefault.subtitle)

        val enabledExplicit = QuickSettingsTileStateResolver.resolveBankingModeTileState(
            imeComponentEnabledSetting = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        )
        assertEquals(Tile.STATE_INACTIVE, enabledExplicit.state)
        assertEquals(QuickSettingsTileStateResolver.SUBTITLE_BANKING_READY, enabledExplicit.subtitle)

        val disabled = QuickSettingsTileStateResolver.resolveBankingModeTileState(
            imeComponentEnabledSetting = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        )
        assertEquals(Tile.STATE_ACTIVE, disabled.state)
        assertEquals(QuickSettingsTileStateResolver.SUBTITLE_BANKING_PAUSED, disabled.subtitle)

        val disabledUser = QuickSettingsTileStateResolver.resolveBankingModeTileState(
            imeComponentEnabledSetting = PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
        )
        assertEquals(Tile.STATE_ACTIVE, disabledUser.state)
        assertEquals(QuickSettingsTileStateResolver.SUBTITLE_BANKING_PAUSED, disabledUser.subtitle)
    }

    @Test
    fun `formatAddTileResultMessage maps StatusBarManager result codes cleanly`() {
        assertEquals(
            "Switch keyboard tile added to Quick Settings",
            QuickSettingsTileStateResolver.formatAddTileResultMessage(
                "Switch keyboard",
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED
            )
        )
        assertEquals(
            "Banking mode tile is already in Quick Settings",
            QuickSettingsTileStateResolver.formatAddTileResultMessage(
                "Banking mode",
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
            )
        )
        assertNull(
            QuickSettingsTileStateResolver.formatAddTileResultMessage(
                "Switch keyboard",
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED
            )
        )
        assertEquals(
            "Could not add Banking mode tile — add it from Quick Settings edit menu",
            QuickSettingsTileStateResolver.formatAddTileResultMessage("Banking mode", 1000)
        )
    }
}
