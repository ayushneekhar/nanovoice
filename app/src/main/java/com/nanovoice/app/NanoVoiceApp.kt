package com.nanovoice.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.util.Log
import com.nanovoice.app.asr.OnnxTranscriptionEngine
import com.nanovoice.app.asr.VocabReplacementEntry
import com.nanovoice.app.asr.NumberNormalizer
import com.nanovoice.app.asr.VocabularyReplacer
import com.nanovoice.app.data.ModelSpec
import com.nanovoice.app.data.SettingsRepository
import com.nanovoice.app.data.TranscriptMode
import com.nanovoice.app.download.ModelDownloader
import com.nanovoice.app.keyboard.clipboard.ClipboardHistoryStore
import com.nanovoice.app.keyboard.dict.DictionaryEngine
import com.nanovoice.app.keyboard.dict.PersonalLanguageModelDb
import com.nanovoice.app.keyboard.snippets.SnippetEngine
import com.nanovoice.app.keyboard.snippets.SnippetEntry
import com.nanovoice.app.keyboard.swipe.SwipeDecoder
import com.nanovoice.app.keyboard.touch.AdaptiveTouchCalibrator
import com.nanovoice.app.keyboard.touch.TouchCalibrationStore
import com.nanovoice.app.training.TrainingLogRepository
import com.nanovoice.app.update.AppUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

class NanoVoiceApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dictLoading = AtomicBoolean(false)
    private val _dictionariesReady = MutableStateFlow(false)
    val dictionariesReady: StateFlow<Boolean> = _dictionariesReady.asStateFlow()

    private val _vocabReplacements = MutableStateFlow<List<VocabReplacementEntry>>(VocabularyReplacer.DEFAULT_ENTRIES)
    val vocabReplacements: StateFlow<List<VocabReplacementEntry>> = _vocabReplacements.asStateFlow()

    private val _snippets = MutableStateFlow<List<SnippetEntry>>(SnippetEngine.DEFAULT_SNIPPETS)
    val snippets: StateFlow<List<SnippetEntry>> = _snippets.asStateFlow()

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
    lateinit var trainingLogRepository: TrainingLogRepository
        private set

    /** Per-key touch offsets + key-confusion costs, shared by the keyboard view and autocorrect. */
    val touchCalibrator = AdaptiveTouchCalibrator()
    private lateinit var touchCalibrationStore: TouchCalibrationStore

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
        trainingLogRepository = TrainingLogRepository.createDefault(this)

        touchCalibrationStore = TouchCalibrationStore(this)
        touchCalibrationStore.loadInto(touchCalibrator)
        touchCalibrator.enabled = settingsRepository.settings.value.adaptiveTouchCalibration
        dictionaryEngine.spatialCostProvider = touchCalibrator
        appScope.launch {
            settingsRepository.settings
                .map { it.adaptiveTouchCalibration }
                .distinctUntilChanged()
                .collect { touchCalibrator.enabled = it }
        }

        appScope.launch {
            refreshPowerUserStores()
        }
        ensureDictionariesLoaded()
    }

    suspend fun refreshPowerUserStores() {
        runCatching {
            _vocabReplacements.value = personalLanguageModelDb.loadVocabReplacements()
        }.onFailure { e -> Log.e(TAG, "Failed to load vocab replacements", e) }
        runCatching {
            _snippets.value = personalLanguageModelDb.loadSnippets()
        }.onFailure { e -> Log.e(TAG, "Failed to load snippets", e) }
    }

    suspend fun upsertVocabReplacement(spoken: String, replacement: String, editingId: Long? = null) {
        _vocabReplacements.value = personalLanguageModelDb.upsertVocabReplacement(spoken, replacement, editingId)
    }

    suspend fun deleteVocabReplacement(id: Long) {
        _vocabReplacements.value = personalLanguageModelDb.deleteVocabReplacement(id)
    }

    suspend fun resetDefaultVocabReplacements() {
        _vocabReplacements.value = personalLanguageModelDb.resetDefaultVocabReplacements()
    }

    suspend fun upsertSnippet(trigger: String, expansion: String, editingId: Long? = null) {
        _snippets.value = personalLanguageModelDb.upsertSnippet(trigger, expansion, editingId)
    }

    suspend fun deleteSnippet(id: Long) {
        _snippets.value = personalLanguageModelDb.deleteSnippet(id)
    }

    /**
     * Applies user-configured + default ASR pronunciation fixes and personal-LM vocabulary biasing
     * when enabled in settings. Zero-latency & thread-safe.
     */
    fun applyAsrVocabularyBiasing(text: String): String {
        if (text.isEmpty() || !settingsRepository.settings.value.vocabBiasingEnabled) {
            return text
        }
        return VocabularyReplacer.apply(
            text = text,
            rules = _vocabReplacements.value,
            personalWords = dictionaryEngine.personalWordsSnapshot(),
            isKnownBaseWord = { word -> dictionaryEngine.isBaseDictionaryWord(word) }
        )
    }

    /**
     * Full transcript post-processing: vocabulary biasing, then spoken-number normalization
     * ("nine three five one" -> "9351"). Numbers are only normalized in Clean mode with
     * [com.nanovoice.app.data.AppSettings.normalizeNumbers] on, so Verbatim stays verbatim.
     */
    fun postProcessTranscript(text: String): String {
        val biased = applyAsrVocabularyBiasing(text)
        if (biased.isEmpty()) return biased
        val settings = settingsRepository.settings.value
        if (!settings.normalizeNumbers || settings.transcriptMode != TranscriptMode.CLEAN) {
            return biased
        }
        return NumberNormalizer.normalize(biased)
    }

    fun saveTouchCalibration() {
        touchCalibrationStore.saveIfChanged(touchCalibrator)
    }

    /** Restores the per-key offsets and confusion counts mined from the training export. */
    fun resetTouchCalibration() {
        touchCalibrator.resetToSeed()
        touchCalibrationStore.saveIfChanged(touchCalibrator)
    }

    fun ensureDictionariesLoaded() {
        if (dictionaryEngine.isLoaded && swipeDecoder.isReady) return
        if (!dictLoading.compareAndSet(false, true)) return

        appScope.launch {
            try {
                val enableHinglish = settingsRepository.settings.value.hinglishEnabled
                if (!dictionaryEngine.isLoaded) {
                    val enStream = openDictAsset("en_dict")
                    if (enStream == null) {
                        Log.e(TAG, "Failed to locate English dictionary asset (en_dict.txt / en_dict.txt.gz)")
                        return@launch
                    }
                    enStream.use { en ->
                        val hiStream = openDictAsset("hinglish_dict")
                        if (hiStream != null) {
                            hiStream.use { hi ->
                                dictionaryEngine.loadFromAutoStreams(en, hi, enableHinglish)
                            }
                        } else {
                            dictionaryEngine.loadFromAutoStreams(en, null, enableHinglish)
                        }
                    }
                }

                // Stage 1: load SQLite personal LM first (<5ms) so learned emails, phone numbers,
                // custom words & bigrams are ready before the first prediction refresh!
                runCatching { personalLanguageModelDb.loadInto(dictionaryEngine) }
                    .onFailure { e -> Log.e(TAG, "Failed to load personal LM DB", e) }

                // Stage 2: build top 3,500 words immediately (~30ms) so swipe-to-type works right away
                swipeDecoder.buildTemplates(dictionaryEngine.topWordsForSwipe(3_500), maxWords = 3_500)
                _dictionariesReady.value = true

                // Stage 3: expand swipe templates to full 24,000 vocabulary
                swipeDecoder.buildTemplates(dictionaryEngine.topWordsForSwipe(24_000), maxWords = 24_000)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load dictionary or build swipe templates", e)
            } finally {
                dictLoading.set(false)
            }
        }
    }

    private fun openDictAsset(baseName: String): InputStream? {
        for (candidate in listOf("$baseName.txt", "$baseName.txt.gz")) {
            val stream = runCatching { assets.open(candidate) }.getOrNull()
            if (stream != null) return stream
        }
        return null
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
        private const val TAG = "NanoVoiceApp"
        const val DOWNLOAD_CHANNEL_ID = "nanovoice_model_download"
    }
}
