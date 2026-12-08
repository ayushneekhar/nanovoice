package com.nanovoice.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun readSettings(): AppSettings {
        val mode = TranscriptMode.fromKey(prefs.getString(KEY_MODE, TranscriptMode.CLEAN.key))
        val language = LanguageOption.fromCode(prefs.getString(KEY_LANGUAGE, LanguageOption.AUTO.code))
        val autoSwitch = prefs.getBoolean(KEY_AUTO_SWITCH_BACK, true)
        val idleTimeout = prefs.getInt(KEY_IDLE_UNLOAD_SEC, AppSettings.DEFAULT_IDLE_TIMEOUT_SEC)
            .coerceIn(15, 3600)
        return AppSettings(
            transcriptMode = mode,
            language = language,
            autoSwitchBack = autoSwitch,
            idleUnloadTimeoutSec = idleTimeout
        )
    }

    fun setTranscriptMode(mode: TranscriptMode) {
        prefs.edit().putString(KEY_MODE, mode.key).apply()
        _settings.value = _settings.value.copy(transcriptMode = mode)
    }

    fun toggleTranscriptMode(): TranscriptMode {
        val next = if (_settings.value.transcriptMode == TranscriptMode.CLEAN) {
            TranscriptMode.VERBATIM
        } else {
            TranscriptMode.CLEAN
        }
        setTranscriptMode(next)
        return next
    }

    fun setLanguage(language: LanguageOption) {
        prefs.edit().putString(KEY_LANGUAGE, language.code).apply()
        _settings.value = _settings.value.copy(language = language)
    }

    fun setAutoSwitchBack(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SWITCH_BACK, enabled).apply()
        _settings.value = _settings.value.copy(autoSwitchBack = enabled)
    }

    fun setIdleUnloadTimeoutSec(seconds: Int) {
        val clamped = seconds.coerceIn(15, 3600)
        prefs.edit().putInt(KEY_IDLE_UNLOAD_SEC, clamped).apply()
        _settings.value = _settings.value.copy(idleUnloadTimeoutSec = clamped)
    }

    companion object {
        private const val PREFS_NAME = "nanovoice_settings"
        private const val KEY_MODE = "transcript_mode"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_AUTO_SWITCH_BACK = "auto_switch_back"
        private const val KEY_IDLE_UNLOAD_SEC = "idle_unload_sec"
    }
}
