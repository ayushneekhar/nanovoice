package com.nanovoice.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.nanovoice.app.asr.OnnxTranscriptionEngine
import com.nanovoice.app.data.ModelSpec
import com.nanovoice.app.data.SettingsRepository
import com.nanovoice.app.download.ModelDownloader
import java.io.File

class NanoVoiceApp : Application() {

    lateinit var modelDir: File
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var modelDownloader: ModelDownloader
        private set
    lateinit var transcriptionEngine: OnnxTranscriptionEngine
        private set

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()

        modelDir = ModelSpec.modelRootDir(filesDir)
        settingsRepository = SettingsRepository(this)
        modelDownloader = ModelDownloader(modelDir)
        // Strictly lazy: does NOT load any ONNX graphs until first dictation invocation
        transcriptionEngine = OnnxTranscriptionEngine(modelDir, settingsRepository)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                DOWNLOAD_CHANNEL_ID,
                getString(R.string.notification_channel_download),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_download_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val DOWNLOAD_CHANNEL_ID = "nanovoice_model_download"
    }
}
