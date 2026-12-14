package com.nanovoice.app.keyboard.clipboard

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class DetectedOtpEvent(
    val code: String,
    val sourceKey: String,
    val timestampMs: Long
)

/**
 * Lightweight in-process bus connecting [SmsOtpObserver] and [OtpNotificationListenerService]
 * directly to [com.nanovoice.app.ime.NanoVoiceImeService] so incoming OTPs surface immediately
 * even while the keyboard is already open, and survive close/reopen within their TTL.
 */
object OtpInboxBus {
    private val _latestOtp = MutableStateFlow<DetectedOtpEvent?>(null)
    val latestOtp: StateFlow<DetectedOtpEvent?> = _latestOtp.asStateFlow()

    fun publish(code: String, sourceKey: String, timestampMs: Long = System.currentTimeMillis()) {
        val cleaned = code.trim()
        if (cleaned.isEmpty()) return
        val current = _latestOtp.value
        if (current != null && current.code == cleaned && current.sourceKey == sourceKey) {
            return
        }
        _latestOtp.value = DetectedOtpEvent(
            code = cleaned,
            sourceKey = sourceKey,
            timestampMs = timestampMs
        )
    }

    fun clearIfMatches(code: String, sourceKey: String? = null) {
        val current = _latestOtp.value ?: return
        if (current.code == code && (sourceKey == null || current.sourceKey == sourceKey)) {
            _latestOtp.value = null
        }
    }
}
