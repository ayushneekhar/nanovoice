package com.nanovoice.app.data

import com.google.gson.stream.JsonReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

data class ModelManifest(
    val sampleRate: Int = 16000,
    val featureBins: Int = 128,
    val fftSize: Int = 512,
    val windowSize: Int = 400,
    val hopSize: Int = 160,
    val dither: Float = 1e-5f,
    val preemphasis: Float = 0.97f,
    val maxChunkSamples: Int = 560_000,
    val boundarySearchSamples: Int = 80_000,
    val energyWindowSamples: Int = 1_600,
    val eosTokenId: Int = 3,
    val maxLength: Int = 512,
    val prompts: Map<String, Map<String, IntArray>> = DEFAULT_PROMPTS
) {
    fun promptFor(language: LanguageOption, mode: TranscriptMode): IntArray {
        val langPrompts = prompts[language.code] ?: prompts["auto"] ?: DEFAULT_PROMPTS.getValue("auto")
        return langPrompts[mode.key]
            ?: langPrompts[TranscriptMode.CLEAN.key]
            ?: DEFAULT_PROMPTS.getValue("auto").getValue(TranscriptMode.CLEAN.key)
    }

    companion object {
        private val LANG_TOKEN_IDS: Map<String, Int> = mapOf(
            "auto" to 21,
            "ar" to 28,
            "de" to 76,
            "el" to 77,
            "en" to 62,
            "es" to 169,
            "fr" to 69,
            "it" to 97,
            "ja" to 98,
            "ko" to 110,
            "nl" to 60,
            "pl" to 148,
            "pt" to 149,
            "vi" to 194,
            "zh" to 50
        )

        val DEFAULT_PROMPTS: Map<String, Map<String, IntArray>> = LANG_TOKEN_IDS.mapValues { (_, langId) ->
            mapOf(
                "verbatim" to intArrayOf(13764, 7, 4, 5, 221, langId),
                "clean" to intArrayOf(13764, 7, 4, 5, 222, langId)
            )
        }

        fun loadFromFile(file: File): ModelManifest =
            FileInputStream(file).use { loadFromStream(it) }

        fun loadFromStream(stream: InputStream): ModelManifest {
            var sampleRate = 16000
            var featureBins = 128
            var fftSize = 512
            var windowSize = 400
            var hopSize = 160
            var dither = 1e-5f
            var preemphasis = 0.97f
            var maxChunkSamples = 560_000
            var boundarySearchSamples = 80_000
            var energyWindowSamples = 1_600
            var eosTokenId = 3
            var maxLength = 512
            val prompts = LinkedHashMap<String, Map<String, IntArray>>()

            JsonReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "sample_rate" -> sampleRate = reader.nextInt()
                        "feature_bins" -> featureBins = reader.nextInt()
                        "fft_size" -> fftSize = reader.nextInt()
                        "window_size" -> windowSize = reader.nextInt()
                        "hop_size" -> hopSize = reader.nextInt()
                        "dither" -> dither = reader.nextDouble().toFloat()
                        "preemphasis" -> preemphasis = reader.nextDouble().toFloat()
                        "max_chunk_samples" -> maxChunkSamples = reader.nextInt()
                        "boundary_search_samples" -> boundarySearchSamples = reader.nextInt()
                        "energy_window_samples" -> energyWindowSamples = reader.nextInt()
                        "eos_token_id" -> eosTokenId = reader.nextInt()
                        "max_length" -> maxLength = reader.nextInt()
                        "prompts" -> {
                            reader.beginObject()
                            while (reader.hasNext()) {
                                val langKey = reader.nextName()
                                val modeMap = LinkedHashMap<String, IntArray>()
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    val modeKey = reader.nextName()
                                    val ids = ArrayList<Int>(8)
                                    reader.beginArray()
                                    while (reader.hasNext()) {
                                        ids.add(reader.nextInt())
                                    }
                                    reader.endArray()
                                    modeMap[modeKey] = ids.toIntArray()
                                }
                                reader.endObject()
                                prompts[langKey] = modeMap
                            }
                            reader.endObject()
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            }

            return ModelManifest(
                sampleRate = sampleRate,
                featureBins = featureBins,
                fftSize = fftSize,
                windowSize = windowSize,
                hopSize = hopSize,
                dither = dither,
                preemphasis = preemphasis,
                maxChunkSamples = maxChunkSamples,
                boundarySearchSamples = boundarySearchSamples,
                energyWindowSamples = energyWindowSamples,
                eosTokenId = eosTokenId,
                maxLength = maxLength,
                prompts = if (prompts.isNotEmpty()) prompts else DEFAULT_PROMPTS
            )
        }
    }
}
