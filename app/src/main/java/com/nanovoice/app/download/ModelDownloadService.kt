package com.nanovoice.app.download

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.nanovoice.app.MainActivity
import com.nanovoice.app.NanoVoiceApp
import com.nanovoice.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service keeping the ~482 MB Hugging Face model download alive
 * with a persistent progress notification and one-tap Pause button.
 */
class ModelDownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var downloadJob: Job? = null
    private var progressObserverJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_START) {
            stopDownload()
            return START_NOT_STICKY
        }
        if (downloadJob?.isActive == true) return START_NOT_STICKY
        try {
            startForegroundWithNotification(
                buildNotification(
                    title = "Downloading Cohere Transcribe 2 Nano",
                    text = "Connecting to Hugging Face…",
                    progress = 0,
                    indeterminate = true
                )
            )
            beginDownload()
        } catch (e: RuntimeException) {
            (application as NanoVoiceApp).modelDownloader.reportServiceError(
                "Could not start download. Open NanoVoice and try again."
            )
            stopDownload()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopDownload()
        (application as NanoVoiceApp).modelDownloader.reportServiceError(
            "Android paused the download. Reopen NanoVoice to resume."
        )
    }

    private fun stopDownload() {
        progressObserverJob?.cancel()
        progressObserverJob = null
        val job = downloadJob
        downloadJob = null
        job?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForegroundWithNotification(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun beginDownload() {
        val app = application as NanoVoiceApp
        val downloader = app.modelDownloader
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        progressObserverJob?.cancel()
        progressObserverJob = scope.launch {
            var lastNotifMs = 0L
            downloader.state.collect { state ->
                val now = SystemClock.elapsedRealtime()
                when (state) {
                    is DownloadState.Downloading -> {
                        if (now - lastNotifMs >= 500L) {
                            lastNotifMs = now
                            val pct = (state.progress * 100f).toInt().coerceIn(0, 100)
                            val mbDone = state.bytesDownloaded / (1024f * 1024f)
                            val mbTotal = state.totalBytes / (1024f * 1024f)
                            val speedMb = state.speedBytesPerSec / (1024f * 1024f)
                            val speedStr = if (speedMb > 0.05f) " · %.1f MB/s".format(speedMb) else ""
                            nm.notify(
                                NOTIFICATION_ID,
                                buildNotification(
                                    title = "Downloading NanoVoice Model ($pct%)",
                                    text = "%.1f / %.1f MB%s".format(mbDone, mbTotal, speedStr),
                                    progress = pct,
                                    indeterminate = false
                                )
                            )
                        }
                    }
                    is DownloadState.Verifying -> {
                        nm.notify(
                            NOTIFICATION_ID,
                            buildNotification(
                                title = "Verifying SHA-256 checksums…",
                                text = "${state.currentFile} (${state.fileIndex}/${state.totalFiles})",
                                progress = 100,
                                indeterminate = true
                            )
                        )
                    }
                    else -> Unit
                }
            }
        }

        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                downloader.downloadAll()
            } finally {
                // An old cancelled transfer must not stop a newly resumed service.
                if (downloadJob === coroutineContext[Job]) {
                    downloadJob = null
                    stopDownload()
                }
            }
        }
        downloadJob = job
        job.start()
    }

    private fun buildNotification(
        title: String,
        text: String,
        progress: Int,
        indeterminate: Boolean
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val cancelIntent = Intent(this, ModelDownloadService::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPending = PendingIntent.getService(
            this,
            1,
            cancelIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, NanoVoiceApp.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download_notif)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, indeterminate)
            .addAction(0, "Pause", cancelPending)
            .build()
    }

    override fun onDestroy() {
        downloadJob?.cancel()
        progressObserverJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.nanovoice.app.download.START"
        const val ACTION_CANCEL = "com.nanovoice.app.download.CANCEL"
        private const val NOTIFICATION_ID = 4201

        fun startDownload(context: Context) {
            val intent = Intent(context, ModelDownloadService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun cancelDownload(context: Context) {
            val intent = Intent(context, ModelDownloadService::class.java).apply {
                action = ACTION_CANCEL
            }
            context.startService(intent)
        }
    }
}
