package com.nanovoice.app.asr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.nanovoice.app.audio.AudioChunker
import com.nanovoice.app.audio.SilenceTrimmer
import com.nanovoice.app.data.LanguageOption
import com.nanovoice.app.data.ModelManifest
import com.nanovoice.app.data.ModelSpec
import com.nanovoice.app.data.SettingsRepository
import com.nanovoice.app.data.TranscriptMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.Executors
import kotlin.math.min

enum class EngineState {
    UNLOADED,
    LOADING,
    READY,
    TRANSCRIBING
}

data class TranscriptionResult(
    val text: String,
    val inferenceMs: Long,
    val modelLoadMs: Long,
    val audioDurationMs: Long,
    val tokenCount: Int
) {
    /** Real-time factor inverse: audioDuration / inferenceTime (higher is faster, e.g. 12.5x). */
    val rtfx: Float
        get() = if (inferenceMs > 0L) audioDurationMs.toFloat() / inferenceMs.toFloat() else 0f
}

/**
 * Lazy-loading ONNX Runtime inference engine for Cohere Transcribe 2.0 Nano (450M).
 *
 * - Runs exclusively on a dedicated single-threaded background dispatcher.
 * - Loads `encoder/model.onnx`, `cache_init/model.onnx`, and `decoder/model.onnx` from disk paths
 *   so ONNX Runtime automatically resolves sibling `*.onnx.data` external weights.
 * - Auto-unloads all sessions, frontend tables, and tokenizer after the configurable idle timeout
 *   so background memory stays ~0 MB and CPU stays 0% when not dictating.
 */
class OnnxTranscriptionEngine(
    private val modelDir: File,
    private val settingsRepository: SettingsRepository
) {
    private val _state = MutableStateFlow(EngineState.UNLOADED)
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private val inferenceExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "NanoVoice-ORT-Inference").apply {
            priority = Thread.NORM_PRIORITY + 1
        }
    }
    private val inferenceDispatcher = inferenceExecutor.asCoroutineDispatcher()
    private val timerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var idleUnloadJob: Job? = null

    // Guarded by inferenceDispatcher (single thread)
    private var env: OrtEnvironment? = null
    private var encoderSession: OrtSession? = null
    private var cacheInitSession: OrtSession? = null
    private var decoderSession: OrtSession? = null
    private var frontend: AudioFrontend? = null
    private var tokenizer: CohereTokenizer? = null
    private var manifest: ModelManifest? = null

    fun isModelAvailableOnDisk(): Boolean = ModelSpec.isQuickReady(modelDir)

    suspend fun transcribe(
        rawAudio: FloatArray,
        languageOverride: LanguageOption? = null,
        modeOverride: TranscriptMode? = null,
        trimSilence: Boolean = true
    ): TranscriptionResult = withContext(inferenceDispatcher) {
        cancelIdleUnloadTimer()

        val settings = settingsRepository.settings.value
        val language = languageOverride ?: settings.language
        val mode = modeOverride ?: settings.transcriptMode

        val audio = if (trimSilence) SilenceTrimmer.trim(rawAudio) else rawAudio
        val audioDurationMs = (audio.size * 1000L) / SAMPLE_RATE

        if (audio.size < MIN_AUDIO_SAMPLES) {
            scheduleIdleUnloadTimer(settings.idleUnloadTimeoutSec)
            return@withContext TranscriptionResult(
                text = "",
                inferenceMs = 0L,
                modelLoadMs = 0L,
                audioDurationMs = audioDurationMs,
                tokenCount = 0
            )
        }

        var loadMs = 0L
        if (!isLoadedLocked()) {
            _state.value = EngineState.LOADING
            val loadStart = System.nanoTime()
            try {
                loadSessionsLocked()
            } catch (e: Exception) {
                unloadLocked()
                throw e
            }
            loadMs = (System.nanoTime() - loadStart) / 1_000_000L
        }

        _state.value = EngineState.TRANSCRIBING
        val inferStart = System.nanoTime()
        var totalTokens = 0
        val chunkTexts = ArrayList<String>()

        try {
            val loadedManifest = manifest!!
            val chunks = AudioChunker.split(
                audio = audio,
                maxChunkSamples = loadedManifest.maxChunkSamples,
                boundarySearchSamples = loadedManifest.boundarySearchSamples,
                energyWindowSamples = loadedManifest.energyWindowSamples
            )
            for (chunk in chunks) {
                if (chunk.size < MIN_AUDIO_SAMPLES) continue
                val (chunkText, count) = transcribeChunkLocked(chunk, language, mode)
                totalTokens += count
                if (chunkText.isNotEmpty()) {
                    chunkTexts.add(chunkText)
                }
            }
        } finally {
            _state.value = if (isLoadedLocked()) EngineState.READY else EngineState.UNLOADED
            scheduleIdleUnloadTimer(settingsRepository.settings.value.idleUnloadTimeoutSec)
        }

        val inferMs = (System.nanoTime() - inferStart) / 1_000_000L
        TranscriptionResult(
            text = chunkTexts.joinToString(" ").trim(),
            inferenceMs = inferMs,
            modelLoadMs = loadMs,
            audioDurationMs = audioDurationMs,
            tokenCount = totalTokens
        )
    }

    suspend fun unloadNow() = withContext(inferenceDispatcher) {
        cancelIdleUnloadTimer()
        unloadLocked()
    }

    fun rescheduleIdleTimer(timeoutSec: Int) {
        if (_state.value == EngineState.READY) {
            scheduleIdleUnloadTimer(timeoutSec)
        }
    }

    private fun cancelIdleUnloadTimer() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
    }

    private fun scheduleIdleUnloadTimer(timeoutSec: Int) {
        cancelIdleUnloadTimer()
        if (_state.value == EngineState.UNLOADED) return
        val delayMs = timeoutSec.coerceAtLeast(15) * 1000L
        idleUnloadJob = timerScope.launch {
            delay(delayMs)
            withContext(inferenceDispatcher) {
                if (_state.value == EngineState.READY) {
                    unloadLocked()
                }
            }
        }
    }

    private fun isLoadedLocked(): Boolean =
        encoderSession != null && cacheInitSession != null && decoderSession != null &&
            frontend != null && tokenizer != null && manifest != null

    private fun loadSessionsLocked() {
        require(ModelSpec.isQuickReady(modelDir)) {
            "Model files are not downloaded yet."
        }

        val loadedManifest = ModelManifest.loadFromFile(File(modelDir, "manifest.json"))
        val loadedFrontend = AudioFrontend.loadFromFile(
            file = File(modelDir, "frontend.f32"),
            featureBins = loadedManifest.featureBins,
            fftSize = loadedManifest.fftSize,
            windowSize = loadedManifest.windowSize,
            hopSize = loadedManifest.hopSize,
            dither = loadedManifest.dither,
            preemphasis = loadedManifest.preemphasis
        )
        val loadedTokenizer = CohereTokenizer.loadFromFile(File(modelDir, "tokenizer.json"))

        val ortEnv = OrtEnvironment.getEnvironment()
        val threads = min(4, Runtime.getRuntime().availableProcessors().coerceAtLeast(1))

        fun openSession(relativePath: String, enableArena: Boolean): OrtSession {
            val file = File(modelDir, relativePath)
            require(file.isFile) { "Missing ONNX graph: ${file.absolutePath}" }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                setCPUArenaAllocator(enableArena)
            }
            return opts.use { ortEnv.createSession(file.absolutePath, it) }
        }

        // Per whisperian/cohere-transcribe-2.0-nano-onnx: full opt for Nano, arena on decoder only
        val enc = openSession("encoder/model.onnx", enableArena = false)
        val ci = openSession("cache_init/model.onnx", enableArena = false)
        val dec = openSession("decoder/model.onnx", enableArena = true)

        env = ortEnv
        manifest = loadedManifest
        frontend = loadedFrontend
        tokenizer = loadedTokenizer
        encoderSession = enc
        cacheInitSession = ci
        decoderSession = dec
        _state.value = EngineState.READY
    }

    private fun unloadLocked() {
        try { encoderSession?.close() } catch (_: Exception) {}
        try { cacheInitSession?.close() } catch (_: Exception) {}
        try { decoderSession?.close() } catch (_: Exception) {}
        encoderSession = null
        cacheInitSession = null
        decoderSession = null
        frontend = null
        tokenizer = null
        manifest = null
        _state.value = EngineState.UNLOADED
    }

    private fun transcribeChunkLocked(
        chunk: FloatArray,
        language: LanguageOption,
        mode: TranscriptMode
    ): Pair<String, Int> {
        val ortEnv = env!!
        val enc = encoderSession!!
        val ci = cacheInitSession!!
        val dec = decoderSession!!
        val fe = frontend!!
        val tok = tokenizer!!
        val man = manifest!!

        val feats = fe.computeFeatures(chunk)
        val featTensor = OnnxTensor.createTensor(
            ortEnv,
            FloatBuffer.wrap(feats.features),
            longArrayOf(1L, feats.numFrames.toLong(), feats.numBins.toLong())
        )
        val maskTensor = OnnxTensor.createTensor(ortEnv, arrayOf(feats.attentionMask))

        var encResult: OrtSession.Result? = null
        var cacheInitResult: OrtSession.Result? = null
        val initialSelfCaches = ArrayList<OnnxTensor>()
        var prevDecoderResult: OrtSession.Result? = null

        try {
            // 1. Run encoder
            val encInputs = LinkedHashMap<String, OnnxTensor>(2)
            for (name in enc.inputNames) {
                when (canonicalName(name)) {
                    "input_features" -> encInputs[name] = featTensor
                    "attention_mask" -> encInputs[name] = maskTensor
                }
            }
            encResult = enc.run(encInputs)
            featTensor.close()
            maskTensor.close()

            val encHidden = requireTensor(encResult, "last_hidden_state")
            val encOutMask = requireTensor(encResult, "output.attention_mask")

            // 2. Run cache_init to populate cross-attention KV caches
            val ciInputs = LinkedHashMap<String, OnnxTensor>(2)
            for (name in ci.inputNames) {
                when (name) {
                    "encoder_outputs.last_hidden_state" -> ciInputs[name] = encHidden
                    "encoder_outputs.attention_mask" -> ciInputs[name] = encOutMask
                }
            }
            cacheInitResult = ci.run(ciInputs)

            val crossCacheByCanonical = HashMap<String, OnnxTensor>(8)
            for (outName in ci.outputNames) {
                val tensor = requireTensor(cacheInitResult, outName)
                crossCacheByCanonical[canonicalName(outName)] = tensor
            }

            // Copy outMask into an independent OnnxTensor so we can release encoder's large hidden state immediately!
            val outMaskInfo = encOutMask.info as TensorInfo
            val outMaskBuf = encOutMask.intBuffer
            val outMaskArr = IntArray(outMaskBuf.remaining())
            outMaskBuf.get(outMaskArr)
            val detachedOutMask = OnnxTensor.createTensor(
                ortEnv,
                java.nio.IntBuffer.wrap(outMaskArr),
                outMaskInfo.shape
            )
            encResult.close()
            encResult = null

            try {
                // 3. Initialize empty self-attention KV caches [1, 4, 0, 128]
                val selfCacheByCanonical = HashMap<String, OnnxTensor>(8)
                val decInputInfo = dec.inputInfo
                for ((name, nodeInfo) in decInputInfo) {
                    if (name.startsWith("input.cache.self_attention_cache.")) {
                        val tInfo = nodeInfo.info as? TensorInfo
                        val rawShape = tInfo?.shape
                        val heads = if (rawShape != null && rawShape.size == 4 && rawShape[1] > 0L) {
                            rawShape[1]
                        } else {
                            DEFAULT_SELF_ATTN_HEADS
                        }
                        val headDim = if (rawShape != null && rawShape.size == 4 && rawShape[3] > 0L) {
                            rawShape[3]
                        } else {
                            DEFAULT_HEAD_DIM
                        }
                        val emptyTensor = OnnxTensor.createTensor(
                            ortEnv,
                            FloatBuffer.allocate(0),
                            longArrayOf(1L, heads, 0L, headDim)
                        )
                        initialSelfCaches.add(emptyTensor)
                        selfCacheByCanonical[canonicalName(name)] = emptyTensor
                    }
                }

                // 4. Greedy autoregressive decoding loop
                val prompt = man.promptFor(language, mode)
                val maxSteps = man.maxLength
                val eosId = man.eosTokenId
                val generated = ArrayList<Int>(64)
                val tokenIdArray = LongArray(1)
                var nextToken = -1

                val decInputNames = dec.inputNames
                val decOutputNames = dec.outputNames

                for (step in 0 until maxSteps) {
                    val currentToken = if (step < prompt.size) prompt[step] else nextToken
                    tokenIdArray[0] = currentToken.toLong()

                    val inputIdTensor = OnnxTensor.createTensor(
                        ortEnv,
                        LongBuffer.wrap(tokenIdArray),
                        longArrayOf(1L, 1L)
                    )
                    val decFeed = LinkedHashMap<String, OnnxTensor>(decInputNames.size)
                    for (name in decInputNames) {
                        when {
                            name == "decoder_input_ids" -> decFeed[name] = inputIdTensor
                            name == "encoder_outputs.attention_mask" -> decFeed[name] = detachedOutMask
                            name.startsWith("input.cache.self_attention_cache.") -> {
                                decFeed[name] = selfCacheByCanonical.getValue(canonicalName(name))
                            }
                            name.startsWith("input.cache.cross_attention_cache.") -> {
                                decFeed[name] = crossCacheByCanonical.getValue(canonicalName(name))
                            }
                        }
                    }

                    val stepResult = try {
                        dec.run(decFeed)
                    } finally {
                        inputIdTensor.close()
                    }

                    // Release previous step's self-attention KV cache tensors now that current step finished
                    prevDecoderResult?.close()
                    prevDecoderResult = stepResult

                    // Update self-attention caches (zero-copy handoff to next step)
                    for (outName in decOutputNames) {
                        if (outName.startsWith("output.cache.self_attention_cache.")) {
                            selfCacheByCanonical[canonicalName(outName)] =
                                requireTensor(stepResult, outName)
                        }
                    }

                    val logitsTensor = requireTensor(stepResult, "logits")
                    nextToken = argmaxFloatBuffer(logitsTensor.floatBuffer)

                    if (step >= prompt.size - 1) {
                        if (nextToken == eosId) {
                            break
                        }
                        generated.add(nextToken)
                    }
                }

                val decoded = tok.decode(generated, skipSpecialTokens = true).trim()
                return Pair(decoded, generated.size)
            } finally {
                detachedOutMask.close()
            }
        } finally {
            try { featTensor.close() } catch (_: Exception) {}
            try { maskTensor.close() } catch (_: Exception) {}
            try { prevDecoderResult?.close() } catch (_: Exception) {}
            for (t in initialSelfCaches) {
                try { t.close() } catch (_: Exception) {}
            }
            try { cacheInitResult?.close() } catch (_: Exception) {}
            try { encResult?.close() } catch (_: Exception) {}
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val MIN_AUDIO_SAMPLES = 320 // 20 ms
        private const val DEFAULT_SELF_ATTN_HEADS = 4L
        private const val DEFAULT_HEAD_DIM = 128L

        internal fun canonicalName(name: String): String =
            name.removePrefix("input.").removePrefix("output.")

        private fun requireTensor(result: OrtSession.Result, name: String): OnnxTensor =
            result.get(name).orElse(null) as? OnnxTensor
                ?: throw IllegalStateException("Expected ONNX tensor output '$name'")

        internal fun argmaxFloatBuffer(buffer: FloatBuffer): Int {
            val count = buffer.remaining()
            if (count <= 0) return 0
            var bestIdx = 0
            var bestVal = Float.NEGATIVE_INFINITY
            val basePos = buffer.position()
            for (i in 0 until count) {
                val v = buffer.get(basePos + i)
                if (v > bestVal) {
                    bestVal = v
                    bestIdx = i
                }
            }
            return bestIdx
        }
    }
}
