package com.nanovoice.app.training

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Privacy-safe, zero-jank on-device ML training data storage repository.
 *
 * - Stores JSONL streams (`typing_events.jsonl`, `voice_events.jsonl`, `voice_outcomes.jsonl`)
 *   and 16 kHz mono PCM16 WAV clips (`audio/<utterance_id>.wav`) inside
 *   `context.getExternalFilesDir("training_logs")` so logs require zero runtime permissions
 *   and can be pulled directly via `adb pull` or exported as a `.zip` via `FileProvider`.
 * - Performs all file I/O on a single-threaded background executor (zero UI-thread blocking,
 *   serialized writes with no file corruption).
 * - Enforces a configurable disk cap (default 300 MB) using a smart ring-buffer eviction policy:
 *   oldest clean/accepted voice WAV clips are evicted first while misunderstood/edited clips are
 *   retained longest.
 */
class TrainingLogRepository(
    val rootDir: File,
    private val maxStorageBytes: Long = DEFAULT_MAX_STORAGE_BYTES,
    private val pendingClipProtectionMs: Long = DEFAULT_PENDING_PROTECTION_MS,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val ioExecutor: ExecutorService = createDefaultExecutor()
) {
    val typingEventsFile: File = File(rootDir, TYPING_EVENTS_FILENAME)
    val voiceEventsFile: File = File(rootDir, VOICE_EVENTS_FILENAME)
    val voiceOutcomesFile: File = File(rootDir, VOICE_OUTCOMES_FILENAME)
    val audioDir: File = File(rootDir, AUDIO_DIR_NAME)
    val exportDir: File = File(rootDir, EXPORT_DIR_NAME)

    private val gson: Gson = GsonBuilder()
        .disableHtmlEscaping()
        .serializeSpecialFloatingPointValues()
        .create()

    private val utteranceSeq = AtomicLong(0L)

    // Guarded exclusively by ioExecutor (single-threaded)
    private var statsInitialized = false
    private var typingWordsLogged = 0
    private var typoCorrectionPairs = 0
    private var voiceClipsCount = 0
    private var totalAudioDurationMs = 0L
    private val misunderstoodUtterances = HashSet<String>()
    private val outcomeByUtterance = HashMap<String, Boolean>() // utteranceId -> asrMisunderstood
    private val durationByUtterance = HashMap<String, Long>()   // utteranceId -> durationMs

    private val _stats = MutableStateFlow(TrainingLogStats())
    val stats: StateFlow<TrainingLogStats> = _stats.asStateFlow()

    init {
        ioExecutor.execute {
            runCatching {
                ensureDirectoriesLocked()
                scanStatsLocked()
            }
        }
    }

    fun nextUtteranceId(tsMs: Long = nowProvider()): String {
        val seq = utteranceSeq.incrementAndGet()
        return "u_%013d_%04d".format(Locale.US, tsMs, seq % 10_000L)
    }

    fun logTypingEvent(event: TypingLogEvent) {
        ioExecutor.execute {
            runCatching {
                ensureInitializedLocked()
                val safeEvent = sanitizeTypingEvent(event)
                appendJsonLineLocked(typingEventsFile, gson.toJson(safeEvent))

                typingWordsLogged++
                if (safeEvent.isTypoOrCorrection) {
                    typoCorrectionPairs++
                }
                enforceStorageCapLocked()
                publishStatsLocked()
            }
        }
    }

    fun logVoiceEvent(
        event: VoiceLogEvent,
        pcmSamples: FloatArray? = null
    ) {
        ioExecutor.execute {
            runCatching {
                ensureInitializedLocked()
                var effectiveAudioFile = event.audioFile
                if (pcmSamples != null && pcmSamples.isNotEmpty()) {
                    val relPath = effectiveAudioFile.ifBlank { "$AUDIO_DIR_NAME/${event.utteranceId}.wav" }
                    val wavFile = File(rootDir, relPath)
                    WavAudioWriter.writePcm16MonoWav(
                        samples = pcmSamples,
                        outputFile = wavFile,
                        sampleRate = event.sampleRate
                    )
                    effectiveAudioFile = relPath
                    voiceClipsCount++
                    durationByUtterance[event.utteranceId] = event.durationMs
                    totalAudioDurationMs += event.durationMs
                } else {
                    effectiveAudioFile = ""
                }

                val safeEvent = sanitizeVoiceEvent(event.copy(audioFile = effectiveAudioFile))
                appendJsonLineLocked(voiceEventsFile, gson.toJson(safeEvent))

                enforceStorageCapLocked()
                publishStatsLocked()
            }
        }
    }

    fun logVoiceOutcome(outcome: VoiceOutcomeEvent) {
        ioExecutor.execute {
            runCatching {
                ensureInitializedLocked()
                val safeOutcome = sanitizeVoiceOutcome(outcome)
                appendJsonLineLocked(voiceOutcomesFile, gson.toJson(safeOutcome))

                outcomeByUtterance[safeOutcome.utteranceId] = safeOutcome.asrMisunderstood
                if (safeOutcome.asrMisunderstood) {
                    misunderstoodUtterances.add(safeOutcome.utteranceId)
                }
                enforceStorageCapLocked()
                publishStatsLocked()
            }
        }
    }

    fun refreshStats() {
        ioExecutor.execute {
            runCatching {
                ensureDirectoriesLocked()
                scanStatsLocked()
            }
        }
    }

    suspend fun exportToZip(): File? {
        val deferred = CompletableDeferred<File?>()
        ioExecutor.execute {
            try {
                ensureInitializedLocked()
                deferred.complete(buildExportZipLocked())
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
            }
        }
        return deferred.await()
    }

    suspend fun clearAll() {
        val deferred = CompletableDeferred<Unit>()
        ioExecutor.execute {
            try {
                clearAllLocked()
                deferred.complete(Unit)
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
            }
        }
        deferred.await()
    }

    /**
     * Blocks until all currently queued IO tasks have completed. Useful for deterministic JVM tests.
     */
    fun flushBlocking(timeoutMs: Long = 5_000L): Boolean {
        val future = ioExecutor.submit { /* barrier */ }
        return runCatching {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
            true
        }.getOrDefault(false)
    }

    fun shutdown() {
        ioExecutor.shutdown()
    }

    private fun ensureDirectoriesLocked() {
        if (!rootDir.exists()) rootDir.mkdirs()
        if (!audioDir.exists()) audioDir.mkdirs()
    }

    private fun ensureInitializedLocked() {
        ensureDirectoriesLocked()
        if (!statsInitialized) {
            scanStatsLocked()
        }
    }

    private fun appendJsonLineLocked(file: File, jsonLine: String) {
        file.parentFile?.mkdirs()
        BufferedWriter(
            OutputStreamWriter(FileOutputStream(file, true), StandardCharsets.UTF_8),
            8192
        ).use { writer ->
            writer.write(jsonLine)
            writer.newLine()
        }
    }

    private fun scanStatsLocked() {
        statsInitialized = true
        typingWordsLogged = 0
        typoCorrectionPairs = 0
        voiceClipsCount = 0
        totalAudioDurationMs = 0L
        misunderstoodUtterances.clear()
        outcomeByUtterance.clear()
        durationByUtterance.clear()

        if (typingEventsFile.isFile) {
            typingEventsFile.forEachLine(StandardCharsets.UTF_8) { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty()) return@forEachLine
                runCatching {
                    val obj = JsonParser.parseString(line).asJsonObject
                    typingWordsLogged++
                    if (obj.get("is_typo_or_correction")?.asBoolean == true) {
                        typoCorrectionPairs++
                    }
                }
            }
        }

        if (voiceEventsFile.isFile) {
            voiceEventsFile.forEachLine(StandardCharsets.UTF_8) { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty()) return@forEachLine
                runCatching {
                    val obj = JsonParser.parseString(line).asJsonObject
                    val uid = obj.get("utterance_id")?.asString ?: return@runCatching
                    val dur = obj.get("duration_ms")?.asLong ?: 0L
                    durationByUtterance[uid] = dur
                }
            }
        }

        if (voiceOutcomesFile.isFile) {
            voiceOutcomesFile.forEachLine(StandardCharsets.UTF_8) { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty()) return@forEachLine
                runCatching {
                    val obj = JsonParser.parseString(line).asJsonObject
                    val uid = obj.get("utterance_id")?.asString ?: return@runCatching
                    val misunderstood = obj.get("asr_misunderstood")?.asBoolean ?: false
                    outcomeByUtterance[uid] = misunderstood
                    if (misunderstood) {
                        misunderstoodUtterances.add(uid)
                    }
                }
            }
        }

        val wavFiles = audioDir.listFiles { f -> f.isFile && f.name.endsWith(".wav") } ?: emptyArray()
        voiceClipsCount = wavFiles.size
        for (wav in wavFiles) {
            val uid = wav.name.removeSuffix(".wav")
            val knownDur = durationByUtterance[uid]
            totalAudioDurationMs += knownDur ?: estimateWavDurationMs(wav)
        }

        publishStatsLocked()
    }

    private fun estimateWavDurationMs(wavFile: File): Long {
        val dataBytes = (wavFile.length() - WavAudioWriter.WAV_HEADER_BYTES).coerceAtLeast(0L)
        val samples = dataBytes / 2L
        return (samples * 1000L) / WavAudioWriter.DEFAULT_SAMPLE_RATE.toLong()
    }

    /**
     * Smart ring-buffer eviction enforcing [maxStorageBytes]:
     * 1. Evicts oldest clips explicitly marked clean/accepted (`asr_misunderstood == false`) first.
     * 2. If still over cap, evicts oldest pending/unlabeled clips older than [pendingClipProtectionMs].
     * 3. Only as a final fallback, evicts oldest misunderstood clips (`asr_misunderstood == true`),
     *    retaining misunderstood/edited clips longest for ASR fine-tuning!
     */
    private fun enforceStorageCapLocked() {
        var totalBytes = computeManagedDiskUsageBytesLocked()
        if (totalBytes <= maxStorageBytes) return

        val wavFiles = audioDir.listFiles { f -> f.isFile && f.name.endsWith(".wav") } ?: emptyArray()
        if (wavFiles.isEmpty()) return

        val nowMs = nowProvider()
        val cleanOldest = ArrayList<File>()
        val stalePendingOldest = ArrayList<File>()
        val protectedMisunderstoodOldest = ArrayList<File>()

        for (wav in wavFiles) {
            val uid = wav.name.removeSuffix(".wav")
            val outcome = outcomeByUtterance[uid]
            when {
                outcome == false -> cleanOldest.add(wav)
                outcome == true -> protectedMisunderstoodOldest.add(wav)
                else -> {
                    val ageMs = nowMs - wav.lastModified()
                    if (ageMs >= pendingClipProtectionMs) {
                        stalePendingOldest.add(wav)
                    } else {
                        protectedMisunderstoodOldest.add(wav)
                    }
                }
            }
        }

        val chronological = compareBy<File>({ it.name }, { it.lastModified() })
        cleanOldest.sortWith(chronological)
        stalePendingOldest.sortWith(chronological)
        protectedMisunderstoodOldest.sortWith(chronological)

        val evictionOrder = ArrayList<File>(wavFiles.size).apply {
            addAll(cleanOldest)
            addAll(stalePendingOldest)
            addAll(protectedMisunderstoodOldest)
        }

        for (wav in evictionOrder) {
            if (totalBytes <= maxStorageBytes) break
            val size = wav.length()
            val uid = wav.name.removeSuffix(".wav")
            val dur = durationByUtterance[uid] ?: estimateWavDurationMs(wav)
            if (wav.delete()) {
                totalBytes = (totalBytes - size).coerceAtLeast(0L)
                voiceClipsCount = (voiceClipsCount - 1).coerceAtLeast(0)
                totalAudioDurationMs = (totalAudioDurationMs - dur).coerceAtLeast(0L)
            }
        }
    }

    private fun computeManagedDiskUsageBytesLocked(): Long {
        var bytes = 0L
        if (typingEventsFile.isFile) bytes += typingEventsFile.length()
        if (voiceEventsFile.isFile) bytes += voiceEventsFile.length()
        if (voiceOutcomesFile.isFile) bytes += voiceOutcomesFile.length()
        val wavs = audioDir.listFiles { f -> f.isFile && f.name.endsWith(".wav") }
        if (wavs != null) {
            for (f in wavs) {
                bytes += f.length()
            }
        }
        return bytes
    }

    private fun publishStatsLocked() {
        _stats.value = TrainingLogStats(
            typingWordsLogged = typingWordsLogged,
            typoCorrectionPairs = typoCorrectionPairs,
            voiceClipsCount = voiceClipsCount,
            totalAudioDurationMs = totalAudioDurationMs,
            voiceMisunderstandingsCount = misunderstoodUtterances.size,
            diskUsageBytes = computeManagedDiskUsageBytesLocked()
        )
    }

    private fun buildExportZipLocked(): File? {
        val filesToPack = ArrayList<Pair<File, String>>()
        if (typingEventsFile.isFile && typingEventsFile.length() > 0L) {
            filesToPack.add(typingEventsFile to TYPING_EVENTS_FILENAME)
        }
        if (voiceEventsFile.isFile && voiceEventsFile.length() > 0L) {
            filesToPack.add(voiceEventsFile to VOICE_EVENTS_FILENAME)
        }
        if (voiceOutcomesFile.isFile && voiceOutcomesFile.length() > 0L) {
            filesToPack.add(voiceOutcomesFile to VOICE_OUTCOMES_FILENAME)
        }
        val wavs = audioDir.listFiles { f -> f.isFile && f.name.endsWith(".wav") }
            ?.sortedBy { it.name }
            .orEmpty()
        for (wav in wavs) {
            filesToPack.add(wav to "$AUDIO_DIR_NAME/${wav.name}")
        }
        if (filesToPack.isEmpty()) return null

        // Clean older export archives so exports never consume extra storage
        if (exportDir.exists()) {
            exportDir.listFiles()?.forEach { it.delete() }
        } else {
            exportDir.mkdirs()
        }

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowProvider()))
        val outZip = File(exportDir, "nanovoice_training_logs_$stamp.zip")
        val buf = ByteArray(16_384)

        ZipOutputStream(BufferedOutputStream(FileOutputStream(outZip))).use { zos ->
            // Write compact manifest entry first
            val manifest = mapOf(
                "schema_version" to TrainingSchema.SCHEMA_VERSION,
                "exported_at_ms" to nowProvider(),
                "typing_words_logged" to typingWordsLogged,
                "typo_correction_pairs" to typoCorrectionPairs,
                "voice_clips_count" to voiceClipsCount,
                "total_audio_duration_ms" to totalAudioDurationMs,
                "voice_misunderstandings_count" to misunderstoodUtterances.size
            )
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(gson.toJson(manifest).toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            for ((file, entryName) in filesToPack) {
                zos.putNextEntry(ZipEntry(entryName))
                BufferedInputStream(FileInputStream(file), buf.size).use { input ->
                    var read = input.read(buf)
                    while (read > 0) {
                        zos.write(buf, 0, read)
                        read = input.read(buf)
                    }
                }
                zos.closeEntry()
            }
        }
        return outZip
    }

    private fun clearAllLocked() {
        if (typingEventsFile.exists()) typingEventsFile.delete()
        if (voiceEventsFile.exists()) voiceEventsFile.delete()
        if (voiceOutcomesFile.exists()) voiceOutcomesFile.delete()
        audioDir.listFiles()?.forEach { it.delete() }
        exportDir.listFiles()?.forEach { it.delete() }

        typingWordsLogged = 0
        typoCorrectionPairs = 0
        voiceClipsCount = 0
        totalAudioDurationMs = 0L
        misunderstoodUtterances.clear()
        outcomeByUtterance.clear()
        durationByUtterance.clear()
        statsInitialized = true
        publishStatsLocked()
    }

    private fun sanitizeTypingEvent(event: TypingLogEvent): TypingLogEvent {
        val rawRes = SecretRedactor.redact(event.rawTyped)
        val committedRes = SecretRedactor.redact(event.committedWord)
        val finalRes = SecretRedactor.redact(event.finalWord)
        val traceRes = SecretRedactor.redact(event.keystrokeTrace)
        val secretDetected = rawRes.wasRedacted || committedRes.wasRedacted ||
            finalRes.wasRedacted || traceRes.wasRedacted

        val safeCandidates = event.candidates.take(3).map {
            it.copy(word = SecretRedactor.redactString(it.word))
        }
        val safePrevWords = event.prevWords.takeLast(2).map { SecretRedactor.redactString(it) }

        return event.copy(
            rawTyped = rawRes.text,
            committedWord = committedRes.text,
            finalWord = finalRes.text,
            // Never leak raw keystrokes or thumb coordinates if the token itself contained a secret/OTP/card
            keystrokeTrace = if (secretDetected) "" else traceRes.text,
            tapPoints = if (secretDetected) emptyList() else event.tapPoints,
            swipePath = if (secretDetected) emptyList() else event.swipePath.take(MAX_SWIPE_PATH_POINTS),
            candidates = safeCandidates,
            prevWords = safePrevWords
        )
    }

    private fun sanitizeVoiceEvent(event: VoiceLogEvent): VoiceLogEvent {
        val rawRes = SecretRedactor.redact(event.rawAsrText)
        val vocabRes = SecretRedactor.redact(event.vocabReplacedText)
        val finalRes = SecretRedactor.redact(event.finalInsertedText)
        val safeLowConf = event.lowConfTokens.map {
            it.copy(text = SecretRedactor.redactString(it.text))
        }
        return event.copy(
            rawAsrText = rawRes.text,
            vocabReplacedText = vocabRes.text,
            finalInsertedText = finalRes.text,
            lowConfTokens = safeLowConf
        )
    }

    private fun sanitizeVoiceOutcome(outcome: VoiceOutcomeEvent): VoiceOutcomeEvent {
        val safeFinal = SecretRedactor.redactString(outcome.userFinalText)
        val safeDiffs = outcome.wordDiffs.map { diff ->
            WordDiffLog(
                heard = SecretRedactor.redactString(diff.heard),
                corrected = SecretRedactor.redactString(diff.corrected)
            )
        }
        return outcome.copy(
            userFinalText = safeFinal,
            wordDiffs = safeDiffs
        )
    }

    companion object {
        const val TRAINING_LOGS_DIR_NAME = "training_logs"
        const val TYPING_EVENTS_FILENAME = "typing_events.jsonl"
        const val VOICE_EVENTS_FILENAME = "voice_events.jsonl"
        const val VOICE_OUTCOMES_FILENAME = "voice_outcomes.jsonl"
        const val AUDIO_DIR_NAME = "audio"
        const val EXPORT_DIR_NAME = "export"

        const val DEFAULT_MAX_STORAGE_BYTES = 300L * 1024L * 1024L // 300 MB
        const val DEFAULT_PENDING_PROTECTION_MS = 60_000L
        const val MAX_SWIPE_PATH_POINTS = 32

        fun resolveStorageDir(context: Context): File {
            val external = runCatching { context.getExternalFilesDir(TRAINING_LOGS_DIR_NAME) }.getOrNull()
            return external ?: File(context.filesDir, TRAINING_LOGS_DIR_NAME)
        }

        fun createDefault(context: Context): TrainingLogRepository =
            TrainingLogRepository(rootDir = resolveStorageDir(context))

        private fun createDefaultExecutor(): ExecutorService =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "NanoVoice-TrainingLog-IO").apply {
                    isDaemon = true
                    priority = Thread.MIN_PRIORITY + 1
                }
            }
    }
}
