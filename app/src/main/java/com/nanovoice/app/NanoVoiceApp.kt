package com.nanovoice.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.nanovoice.app.asr.OnnxTranscriptionEngine
import com.nanovoice.app.data.ModelSpec
import com.nanovoice.app.data.SettingsRepository
import com.nanovoice.app.download.ModelDownloader
import com.nanovoice.app.keyboard.clipboard.ClipboardHistoryStore
import com.nanovoice.app.keyboard.dict.DictionaryEngine
import com.nanovoice.app.keyboard.dict.PersonalLanguageModelDb
import com.nanovoice.app.keyboard.swipe.SwipeDecoder
import com.nanovoice.app.update.AppUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class NanoVoiceApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var modelDir: File
        private set
    lateinit var clipboardImagesDir: File
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var modelDownloader: ModelDownloader
        private set
    lateinit var transcriptionEngine: OnnxTranscriptionEngine
        private set
    lateinit var dictionaryEngine: DictionaryEngine
        private set
    lateinit var personalLanguageModelDb: PersonalLanguageModelDb
        private set
    lateinit var swipeDecoder: SwipeDecoder
        private set
    lateinit var clipboardHistoryStore: ClipboardHistoryStore
        private set
    lateinit var appUpdater: AppUpdater
        private set

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()

        modelDir = ModelSpec.modelRootDir(filesDir)
        clipboardImagesDir = File(filesDir, "clipboard_images").apply { mkdirs() }
        settingsRepository = SettingsRepository(this)
        modelDownloader = ModelDownloader(modelDir)
        // Strictly lazy: does NOT load any ONNX graphs until first dictation invocation
        transcriptionEngine = OnnxTranscriptionEngine(modelDir, settingsRepository)

        dictionaryEngine = DictionaryEngine()
        personalLanguageModelDb = PersonalLanguageModelDb(this)
        swipeDecoder = SwipeDecoder()
        clipboardHistoryStore = ClipboardHistoryStore(
            storageFile = File(filesDir, "clipboard_history.json"),
            imagesDir = clipboardImagesDir
        )
        appUpdater = AppUpdater(this)

        loadDictionariesAsync()
    }

    private fun loadDictionariesAsync() {
        appScope.launch {
            try {
                val enableHinglish = settingsRepository.settings.value.hinglishEnabled
                assets.open("en_dict.txt.gz").use { enStream ->
                    val hiStream = runCatching { assets.open("hinglish_dict.txt.gz") }.getOrNull()
                    if (hiStream != null) {
                        hiStream.use { hs ->
                            dictionaryEngine.loadFromGzipStreams(enStream, hs, enableHinglish)
                        }
                    } else {
                        dictionaryEngine.loadFromGzipStreams(enStream, null, enableHinglish)
                    }
                }
                // Stage 1: build top 3,500 words immediately (~30ms) so swipe-to-type works right away
                swipeDecoder.buildTemplates(dictionaryEngine.topWordsForSwipe(3_500), maxWords = 3_500)

                // Stage 2: load SQLite personal LM & expand swipe templates to full 24,000 vocabulary
                personalLanguageModelDb.loadInto(dictionaryEngine)
                swipeDecoder.buildTemplates(dictionaryEngine.topWordsForSwipe(24_000), maxWords = 24_000)
            } catch (_: Exception) {
            }
        }
    }

    fun updateHinglishEnabled(enabled: Boolean) {
        settingsRepository.setHinglishEnabled(enabled)
        appScope.launch {
            if (dictionaryEngine.setHinglishEnabled(enabled)) {
                swipeDecoder.buildTemplates(dictionaryEngine.topWordsForSwipe(24_000), maxWords = 24_000)
            }
        }
    }

    fun rebuildSwipeTemplatesAsync() {
        appScope.launch {
            if (dictionaryEngine.isLoaded) {
                swipeDecoder.buildTemplates(dictionaryEngine.topWordsForSwipe(24_000), maxWords = 24_000)
            }
        }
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
