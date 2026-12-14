package com.nanovoice.app.keyboard.clipboard

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Automatic local SMS OTP detector using:
 * 1. Live `Telephony.Sms.Intents.SMS_RECEIVED_ACTION` broadcast reception (instantaneous while
 *    the keyboard is open, concatenating multi-part SMS PDUs per sender before extraction).
 * 2. Fallback `ContentObserver` on `Telephony.Sms.Inbox.CONTENT_URI` + on-demand recent-inbox
 *    scan on keyboard open/reopen so OTPs that arrived right before opening the keyboard (or while
 *    closing and reopening it) still surface immediately.
 *
 * Strictly requires the user-granted `RECEIVE_SMS` / `READ_SMS` permission and never persists
 * OTPs to disk clipboard history.
 */
class SmsOtpObserver(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onOtpDetected: (DetectedOtpEvent) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var receiverRegistered = false
    private var contentObserverRegistered = false
    private var debounceJob: Job? = null

    private val smsReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
            val messages = runCatching {
                Telephony.Sms.Intents.getMessagesFromIntent(intent)
            }.getOrNull() ?: return
            if (messages.isEmpty()) return

            // Group multi-part SMS PDUs by sender so split messages are parsed intact
            val grouped = LinkedHashMap<String, StringBuilder>()
            var latestTs = System.currentTimeMillis()
            for (sms in messages) {
                val sender = sms.displayOriginatingAddress ?: sms.originatingAddress ?: "sms"
                val body = sms.displayMessageBody ?: sms.messageBody ?: ""
                if (body.isNotEmpty()) {
                    grouped.getOrPut(sender) { StringBuilder() }.append(body)
                }
                if (sms.timestampMillis > 0L) {
                    latestTs = maxOf(latestTs, sms.timestampMillis)
                }
            }

            val nowMs = System.currentTimeMillis()
            val effectiveTs = if (latestTs in (nowMs - 60_000L)..(nowMs + 10_000L)) latestTs else nowMs

            for ((sender, bodyBuilder) in grouped) {
                val code = OtpCodeExtractor.extract(bodyBuilder.toString()) ?: continue
                val bucket = effectiveTs / 30_000L
                val event = DetectedOtpEvent(
                    code = code,
                    sourceKey = "sms_rx:${sender.lowercase()}:$code:$bucket",
                    timestampMs = effectiveTs
                )
                OtpInboxBus.publish(event.code, event.sourceKey, event.timestampMs)
                mainHandler.post { onOtpDetected(event) }
            }
        }
    }

    private val inboxObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            super.onChange(selfChange, uri)
            debounceJob?.cancel()
            debounceJob = scope.launch(Dispatchers.IO) {
                delay(250L)
                scanRecentSmsInternal(maxAgeMs = RECENT_OTP_WINDOW_MS)
            }
        }
    }

    fun startObserving() {
        if (!receiverRegistered && hasReceiveSmsPermission(context)) {
            try {
                val filter = IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION).apply {
                    priority = IntentFilter.SYSTEM_HIGH_PRIORITY
                }
                ContextCompat.registerReceiver(
                    context,
                    smsReceiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
                receiverRegistered = true
            } catch (_: Exception) {
            }
        }

        if (!contentObserverRegistered && hasReadSmsPermission(context)) {
            try {
                context.contentResolver.registerContentObserver(
                    Telephony.Sms.Inbox.CONTENT_URI,
                    true,
                    inboxObserver
                )
                contentObserverRegistered = true
            } catch (_: Exception) {
            }
        }
    }

    fun stopObserving() {
        debounceJob?.cancel()
        debounceJob = null
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(smsReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        if (contentObserverRegistered) {
            try {
                context.contentResolver.unregisterContentObserver(inboxObserver)
            } catch (_: Exception) {
            }
            contentObserverRegistered = false
        }
    }

    fun scanRecentSmsOtpAsync(maxAgeMs: Long = RECENT_OTP_WINDOW_MS) {
        if (!hasReadSmsPermission(context)) return
        scope.launch(Dispatchers.IO) {
            scanRecentSmsInternal(maxAgeMs)
        }
    }

    private fun scanRecentSmsInternal(maxAgeMs: Long) {
        if (!hasReadSmsPermission(context)) return
        val nowMs = System.currentTimeMillis()
        val cutoffMs = nowMs - maxAgeMs

        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE
        )
        val selection = "${Telephony.Sms.DATE} >= ?"
        val selectionArgs = arrayOf(cutoffMs.toString())
        val sortOrder = "${Telephony.Sms.DATE} DESC"

        try {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(Telephony.Sms._ID)
                val addrCol = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyCol = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateCol = cursor.getColumnIndex(Telephony.Sms.DATE)
                if (bodyCol < 0 || dateCol < 0) return

                var inspected = 0
                while (cursor.moveToNext() && inspected < 6) {
                    inspected++
                    val body = cursor.getString(bodyCol) ?: continue
                    val code = OtpCodeExtractor.extract(body) ?: continue
                    val id = if (idCol >= 0) cursor.getLong(idCol) else 0L
                    val sender = if (addrCol >= 0) cursor.getString(addrCol).orEmpty() else ""
                    val dateMs = cursor.getLong(dateCol).let { ts ->
                        if (ts > 0L && ts <= nowMs + 10_000L) ts else nowMs
                    }
                    val sourceKey = if (id > 0L) {
                        "sms_inbox:$id:$code"
                    } else {
                        "sms_inbox:${sender.lowercase()}:$code:${dateMs / 30_000L}"
                    }
                    val event = DetectedOtpEvent(
                        code = code,
                        sourceKey = sourceKey,
                        timestampMs = dateMs
                    )
                    OtpInboxBus.publish(event.code, event.sourceKey, event.timestampMs)
                    mainHandler.post { onOtpDetected(event) }
                    return
                }
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        const val RECENT_OTP_WINDOW_MS = 180_000L

        fun hasReceiveSmsPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) ==
                PackageManager.PERMISSION_GRANTED

        fun hasReadSmsPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) ==
                PackageManager.PERMISSION_GRANTED

        fun hasSmsPermission(context: Context): Boolean =
            hasReceiveSmsPermission(context) || hasReadSmsPermission(context)

        fun requiredSmsPermissions(): Array<String> = arrayOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS
        )
    }
}
