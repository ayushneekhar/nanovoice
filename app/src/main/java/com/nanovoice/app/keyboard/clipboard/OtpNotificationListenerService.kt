package com.nanovoice.app.keyboard.clipboard

import android.app.Notification
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Optional notification listener for extracting OTPs from incoming messaging/email notifications
 * (Google Messages RCS/SMS, WhatsApp, Telegram, Gmail, etc.), including stacked multi-message
 * notifications (`EXTRA_MESSAGES`, `EXTRA_TEXT_LINES`) and notification quick-copy action chips
 * (e.g. Google Messages' `"Copy 925041"` chip).
 *
 * Remains dormant unless the user explicitly enables NanoVoice in Android Notification Access.
 * Note: On Android 15+, SMS OTPs work without Notification Access via [SmsOtpObserver] because
 * Android 15 redacts OTP text from third-party NotificationListeners unless granted
 * `RECEIVE_SENSITIVE_NOTIFICATIONS`.
 */
class OtpNotificationListenerService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        if (sbn.packageName == packageName) return
        // Ignore ongoing/group-summary container notifications that carry no actual message payload
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notification.extras ?: Bundle.EMPTY
        val code = extractOtpFromNotification(notification, extras) ?: return
        val postTime = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        val sourceKey = "notif:${sbn.packageName}:${sbn.id}:$code:${postTime / 30_000L}"
        OtpInboxBus.publish(code = code, sourceKey = sourceKey, timestampMs = postTime)
    }

    private fun extractOtpFromNotification(notification: Notification, extras: Bundle): String? {
        // 1. Check notification quick-action buttons first (e.g. Google Messages "Copy 925041")
        val actionTitles = notification.actions?.mapNotNull { it.title?.toString() }.orEmpty()
        OtpCodeExtractor.extractFromActionTitles(actionTitles)?.let { return it }

        // 2. Check MessagingStyle stacked messages (newest first)
        @Suppress("DEPRECATION")
        val rawMessages = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (!rawMessages.isNullOrEmpty()) {
            val textsNewestFirst = ArrayList<String>(rawMessages.size)
            for (i in rawMessages.lastIndex downTo 0) {
                val bundle = rawMessages[i] as? Bundle ?: continue
                val msgText = bundle.getCharSequence("text")?.toString()
                if (!msgText.isNullOrBlank()) {
                    textsNewestFirst.add(msgText)
                }
            }
            OtpCodeExtractor.extractFromMessagesNewestFirst(textsNewestFirst)?.let { return it }
        }

        // 3. Check InboxStyle stacked lines (newest first / per-line)
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }
            .orEmpty()
        if (textLines.isNotEmpty()) {
            OtpCodeExtractor.extractFromMessagesNewestFirst(textLines.asReversed())?.let { return it }
        }

        // 4. Check BigText, standard Text, and Title
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        OtpCodeExtractor.extract(bigText)?.let { return it }

        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        OtpCodeExtractor.extract(text)?.let { return it }

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        return OtpCodeExtractor.extract(title)
    }
}
