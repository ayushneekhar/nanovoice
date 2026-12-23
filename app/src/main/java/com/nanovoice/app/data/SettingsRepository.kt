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
        val liveStreaming = prefs.getBoolean(KEY_LIVE_STREAMING, true)
        val voiceCommands = prefs.getBoolean(KEY_VOICE_COMMANDS, true)
        val vocabBiasing = prefs.getBoolean(KEY_VOCAB_BIASING, true)
        val normalizeNumbers = prefs.getBoolean(KEY_NORMALIZE_NUMBERS, true)
        val pauseMediaOnDictation = prefs.getBoolean(KEY_PAUSE_MEDIA_ON_DICTATION, true)
        val autoSwitch = prefs.getBoolean(KEY_AUTO_SWITCH_BACK, false)
        val idleTimeout = prefs.getInt(KEY_IDLE_UNLOAD_SEC, AppSettings.DEFAULT_IDLE_TIMEOUT_SEC)
            .coerceIn(15, 3600)
        val trainingLogging = prefs.getBoolean(KEY_TRAINING_LOGGING, true)

        val autocorrect = prefs.getBoolean(KEY_AUTOCORRECT, true)
        val predictions = prefs.getBoolean(KEY_PREDICTIONS, true)
        val hinglish = prefs.getBoolean(KEY_HINGLISH, true)
        val autoCap = prefs.getBoolean(KEY_AUTO_CAP, true)
        val autoSpacePunct = prefs.getBoolean(KEY_AUTO_SPACE_PUNCTUATION, true)
        val doubleSpace = prefs.getBoolean(KEY_DOUBLE_SPACE_PERIOD, true)
        val swipe = prefs.getBoolean(KEY_SWIPE_TO_TYPE, true)
        val adaptiveTouch = prefs.getBoolean(KEY_ADAPTIVE_TOUCH_CALIBRATION, true)
        val inlineMath = prefs.getBoolean(KEY_INLINE_MATH, true)
        val screenshotToClipboard = prefs.getBoolean(KEY_SCREENSHOT_TO_CLIPBOARD, true)
        val smsOtpAutoDetect = prefs.getBoolean(KEY_SMS_OTP_AUTO_DETECT, true)
        val notificationOtpListener = prefs.getBoolean(KEY_NOTIFICATION_OTP_LISTENER, true)

        val numberRow = prefs.getBoolean(KEY_SHOW_NUMBER_ROW, true)
        val keyPreview = prefs.getBoolean(KEY_SHOW_KEY_PREVIEW, true)
        val longPressMs = prefs.getInt(KEY_LONG_PRESS_MS, AppSettings.DEFAULT_LONG_PRESS_MS)
            .coerceIn(AppSettings.MIN_LONG_PRESS_MS, AppSettings.MAX_LONG_PRESS_MS)
        val kbHeight = prefs.getInt(KEY_KB_HEIGHT_PCT, AppSettings.DEFAULT_KEYBOARD_HEIGHT_PERCENT)
            .coerceIn(AppSettings.MIN_KEYBOARD_HEIGHT_PERCENT, AppSettings.MAX_KEYBOARD_HEIGHT_PERCENT)
        val kbWidth = prefs.getInt(KEY_KB_WIDTH_PCT, AppSettings.DEFAULT_KEYBOARD_WIDTH_PERCENT)
            .coerceIn(AppSettings.MIN_KEYBOARD_WIDTH_PERCENT, AppSettings.MAX_KEYBOARD_WIDTH_PERCENT)
        val kbAlign = KeyboardAlignment.fromKey(prefs.getString(KEY_KB_ALIGNMENT, KeyboardAlignment.CENTER.key))

        val hapticOn = prefs.getBoolean(KEY_HAPTIC_ENABLED, true)
        val hapticStyle = HapticStyle.fromKey(prefs.getString(KEY_HAPTIC_STYLE, HapticStyle.SHARP_CLICK.key))
        val hapticScale = prefs.getFloat(KEY_HAPTIC_SCALE, AppSettings.DEFAULT_HAPTIC_SCALE)
            .coerceIn(AppSettings.MIN_HAPTIC_SCALE, AppSettings.MAX_HAPTIC_SCALE)
        val hapticDur = prefs.getInt(KEY_HAPTIC_PULSE_MS, AppSettings.DEFAULT_HAPTIC_DURATION_MS)
            .coerceIn(AppSettings.MIN_HAPTIC_DURATION_MS, AppSettings.MAX_HAPTIC_DURATION_MS)
        val hapticAmp = prefs.getInt(KEY_HAPTIC_AMPLITUDE, AppSettings.DEFAULT_HAPTIC_AMPLITUDE)
            .coerceIn(AppSettings.MIN_HAPTIC_AMPLITUDE, AppSettings.MAX_HAPTIC_AMPLITUDE)
        val toolbarExpanded = prefs.getBoolean(KEY_TOOLBAR_EXPANDED, false)

        return AppSettings(
            transcriptMode = mode,
            language = language,
            liveStreamingDictation = liveStreaming,
            voiceCommandsEnabled = voiceCommands,
            vocabBiasingEnabled = vocabBiasing,
            normalizeNumbers = normalizeNumbers,
            pauseMediaOnDictation = pauseMediaOnDictation,
            autoSwitchBack = autoSwitch,
            idleUnloadTimeoutSec = idleTimeout,
            trainingLoggingEnabled = trainingLogging,
            autocorrectEnabled = autocorrect,
            predictionsEnabled = predictions,
            hinglishEnabled = hinglish,
            autoCapitalization = autoCap,
            autoSpaceAfterPunctuation = autoSpacePunct,
            doubleSpacePeriod = doubleSpace,
            swipeToTypeEnabled = swipe,
            adaptiveTouchCalibration = adaptiveTouch,
            inlineMathEnabled = inlineMath,
            screenshotToClipboard = screenshotToClipboard,
            smsOtpAutoDetect = smsOtpAutoDetect,
            notificationOtpListenerEnabled = notificationOtpListener,
            showNumberRow = numberRow,
            showKeyPreviewPopup = keyPreview,
            longPressDelayMs = longPressMs,
            keyboardHeightPercent = kbHeight,
            keyboardWidthPercent = kbWidth,
            keyboardAlignment = kbAlign,
            hapticEnabled = hapticOn,
            hapticStyle = hapticStyle,
            hapticScale = hapticScale,
            hapticDurationMs = hapticDur,
            hapticAmplitude = hapticAmp,
            toolbarExpanded = toolbarExpanded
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

    fun setLiveStreamingDictation(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LIVE_STREAMING, enabled).apply()
        _settings.value = _settings.value.copy(liveStreamingDictation = enabled)
    }

    fun toggleLiveStreamingDictation(): Boolean {
        val next = !_settings.value.liveStreamingDictation
        setLiveStreamingDictation(next)
        return next
    }

    fun setVoiceCommandsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_COMMANDS, enabled).apply()
        _settings.value = _settings.value.copy(voiceCommandsEnabled = enabled)
    }

    fun setVocabBiasingEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOCAB_BIASING, enabled).apply()
        _settings.value = _settings.value.copy(vocabBiasingEnabled = enabled)
    }

    fun setNormalizeNumbers(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NORMALIZE_NUMBERS, enabled).apply()
        _settings.value = _settings.value.copy(normalizeNumbers = enabled)
    }

    fun setPauseMediaOnDictation(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PAUSE_MEDIA_ON_DICTATION, enabled).apply()
        _settings.value = _settings.value.copy(pauseMediaOnDictation = enabled)
    }

    fun setTrainingLoggingEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TRAINING_LOGGING, enabled).apply()
        _settings.value = _settings.value.copy(trainingLoggingEnabled = enabled)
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

    fun setAutocorrectEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTOCORRECT, enabled).apply()
        _settings.value = _settings.value.copy(autocorrectEnabled = enabled)
    }

    fun setPredictionsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PREDICTIONS, enabled).apply()
        _settings.value = _settings.value.copy(predictionsEnabled = enabled)
    }

    fun setHinglishEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HINGLISH, enabled).apply()
        _settings.value = _settings.value.copy(hinglishEnabled = enabled)
    }

    fun setAutoCapitalization(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CAP, enabled).apply()
        _settings.value = _settings.value.copy(autoCapitalization = enabled)
    }

    fun setAutoSpaceAfterPunctuation(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SPACE_PUNCTUATION, enabled).apply()
        _settings.value = _settings.value.copy(autoSpaceAfterPunctuation = enabled)
    }

    fun setDoubleSpacePeriod(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DOUBLE_SPACE_PERIOD, enabled).apply()
        _settings.value = _settings.value.copy(doubleSpacePeriod = enabled)
    }

    fun setSwipeToTypeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SWIPE_TO_TYPE, enabled).apply()
        _settings.value = _settings.value.copy(swipeToTypeEnabled = enabled)
    }

    fun setAdaptiveTouchCalibration(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ADAPTIVE_TOUCH_CALIBRATION, enabled).apply()
        _settings.value = _settings.value.copy(adaptiveTouchCalibration = enabled)
    }

    fun setInlineMathEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_INLINE_MATH, enabled).apply()
        _settings.value = _settings.value.copy(inlineMathEnabled = enabled)
    }

    fun setScreenshotToClipboard(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SCREENSHOT_TO_CLIPBOARD, enabled).apply()
        _settings.value = _settings.value.copy(screenshotToClipboard = enabled)
    }

    fun setSmsOtpAutoDetect(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SMS_OTP_AUTO_DETECT, enabled).apply()
        _settings.value = _settings.value.copy(smsOtpAutoDetect = enabled)
    }

    fun setNotificationOtpListenerEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFICATION_OTP_LISTENER, enabled).apply()
        _settings.value = _settings.value.copy(notificationOtpListenerEnabled = enabled)
    }

    fun setShowNumberRow(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_NUMBER_ROW, enabled).apply()
        _settings.value = _settings.value.copy(showNumberRow = enabled)
    }

    fun setShowKeyPreviewPopup(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_KEY_PREVIEW, enabled).apply()
        _settings.value = _settings.value.copy(showKeyPreviewPopup = enabled)
    }

    fun setLongPressDelayMs(ms: Int) {
        val clamped = ms.coerceIn(AppSettings.MIN_LONG_PRESS_MS, AppSettings.MAX_LONG_PRESS_MS)
        prefs.edit().putInt(KEY_LONG_PRESS_MS, clamped).apply()
        _settings.value = _settings.value.copy(longPressDelayMs = clamped)
    }

    fun setKeyboardHeightPercent(percent: Int) {
        val clamped = percent.coerceIn(
            AppSettings.MIN_KEYBOARD_HEIGHT_PERCENT,
            AppSettings.MAX_KEYBOARD_HEIGHT_PERCENT
        )
        prefs.edit().putInt(KEY_KB_HEIGHT_PCT, clamped).apply()
        _settings.value = _settings.value.copy(keyboardHeightPercent = clamped)
    }

    fun setKeyboardWidthPercent(percent: Int) {
        val clamped = percent.coerceIn(
            AppSettings.MIN_KEYBOARD_WIDTH_PERCENT,
            AppSettings.MAX_KEYBOARD_WIDTH_PERCENT
        )
        prefs.edit().putInt(KEY_KB_WIDTH_PCT, clamped).apply()
        _settings.value = _settings.value.copy(keyboardWidthPercent = clamped)
    }

    fun setKeyboardAlignment(alignment: KeyboardAlignment) {
        prefs.edit().putString(KEY_KB_ALIGNMENT, alignment.key).apply()
        _settings.value = _settings.value.copy(keyboardAlignment = alignment)
    }

    fun resetKeyboardSize() {
        prefs.edit()
            .putInt(KEY_KB_HEIGHT_PCT, AppSettings.DEFAULT_KEYBOARD_HEIGHT_PERCENT)
            .putInt(KEY_KB_WIDTH_PCT, AppSettings.DEFAULT_KEYBOARD_WIDTH_PERCENT)
            .putString(KEY_KB_ALIGNMENT, KeyboardAlignment.CENTER.key)
            .apply()
        _settings.value = _settings.value.copy(
            keyboardHeightPercent = AppSettings.DEFAULT_KEYBOARD_HEIGHT_PERCENT,
            keyboardWidthPercent = AppSettings.DEFAULT_KEYBOARD_WIDTH_PERCENT,
            keyboardAlignment = KeyboardAlignment.CENTER
        )
    }

    fun setHapticEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HAPTIC_ENABLED, enabled).apply()
        _settings.value = _settings.value.copy(hapticEnabled = enabled)
    }

    fun setHapticStyle(style: HapticStyle) {
        prefs.edit().putString(KEY_HAPTIC_STYLE, style.key).apply()
        _settings.value = _settings.value.copy(hapticStyle = style)
    }

    fun setHapticScale(scale: Float) {
        val clamped = scale.coerceIn(AppSettings.MIN_HAPTIC_SCALE, AppSettings.MAX_HAPTIC_SCALE)
        prefs.edit().putFloat(KEY_HAPTIC_SCALE, clamped).apply()
        _settings.value = _settings.value.copy(hapticScale = clamped)
    }

    fun setHapticDurationMs(ms: Int) {
        val clamped = ms.coerceIn(AppSettings.MIN_HAPTIC_DURATION_MS, AppSettings.MAX_HAPTIC_DURATION_MS)
        prefs.edit().putInt(KEY_HAPTIC_PULSE_MS, clamped).apply()
        _settings.value = _settings.value.copy(hapticDurationMs = clamped)
    }

    fun setHapticAmplitude(amplitude: Int) {
        val clamped = amplitude.coerceIn(AppSettings.MIN_HAPTIC_AMPLITUDE, AppSettings.MAX_HAPTIC_AMPLITUDE)
        prefs.edit().putInt(KEY_HAPTIC_AMPLITUDE, clamped).apply()
        _settings.value = _settings.value.copy(hapticAmplitude = clamped)
    }

    fun setToolbarExpanded(expanded: Boolean) {
        prefs.edit().putBoolean(KEY_TOOLBAR_EXPANDED, expanded).apply()
        _settings.value = _settings.value.copy(toolbarExpanded = expanded)
    }

    companion object {
        private const val PREFS_NAME = "nanovoice_settings"
        private const val KEY_MODE = "transcript_mode"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_LIVE_STREAMING = "live_streaming_dictation"
        private const val KEY_VOICE_COMMANDS = "voice_commands_enabled"
        private const val KEY_VOCAB_BIASING = "vocab_biasing_enabled"
        private const val KEY_NORMALIZE_NUMBERS = "normalize_numbers"
        private const val KEY_PAUSE_MEDIA_ON_DICTATION = "pause_media_on_dictation"
        private const val KEY_TRAINING_LOGGING = "training_logging_enabled"
        private const val KEY_AUTO_SWITCH_BACK = "auto_switch_back"
        private const val KEY_IDLE_UNLOAD_SEC = "idle_unload_sec"

        private const val KEY_AUTOCORRECT = "autocorrect_enabled"
        private const val KEY_PREDICTIONS = "predictions_enabled"
        private const val KEY_HINGLISH = "hinglish_enabled"
        private const val KEY_AUTO_CAP = "auto_capitalization"
        private const val KEY_AUTO_SPACE_PUNCTUATION = "auto_space_after_punctuation"
        private const val KEY_DOUBLE_SPACE_PERIOD = "double_space_period"
        private const val KEY_SWIPE_TO_TYPE = "swipe_to_type_enabled"
        private const val KEY_ADAPTIVE_TOUCH_CALIBRATION = "adaptive_touch_calibration"
        private const val KEY_INLINE_MATH = "inline_math_enabled"
        private const val KEY_SCREENSHOT_TO_CLIPBOARD = "screenshot_to_clipboard"
        private const val KEY_SMS_OTP_AUTO_DETECT = "sms_otp_auto_detect"
        private const val KEY_NOTIFICATION_OTP_LISTENER = "notification_otp_listener_enabled"

        private const val KEY_SHOW_NUMBER_ROW = "show_number_row"
        private const val KEY_SHOW_KEY_PREVIEW = "show_key_preview_popup"
        private const val KEY_LONG_PRESS_MS = "long_press_delay_ms"
        private const val KEY_KB_HEIGHT_PCT = "kb_height_percent"
        private const val KEY_KB_WIDTH_PCT = "kb_width_percent"
        private const val KEY_KB_ALIGNMENT = "kb_alignment"

        private const val KEY_HAPTIC_ENABLED = "haptic_enabled"
        private const val KEY_HAPTIC_STYLE = "haptic_style"
        private const val KEY_HAPTIC_SCALE = "haptic_scale"
        private const val KEY_HAPTIC_PULSE_MS = "haptic_pulse_ms"
        private const val KEY_HAPTIC_AMPLITUDE = "haptic_amplitude"
        private const val KEY_TOOLBAR_EXPANDED = "toolbar_expanded"
    }
}
