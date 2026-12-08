package com.nanovoice.app.asr

import com.google.gson.stream.JsonReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin decoder for Cohere Transcribe 2.0 Nano's Hugging Face `tokenizer.json`.
 * Uses streaming Gson JsonReader to load only `added_tokens` and `model.vocab`
 * (skipping `normalizer` and `merges` for fast startup and tiny memory footprint).
 *
 * Implements the exact decoder pipeline defined in tokenizer.json:
 * 1. Filter special tokens when skipSpecialTokens = true
 * 2. Replace("▁" -> " ")
 * 3. ByteFallback ("<0xHH>" -> raw byte 0xHH)
 * 4. Fuse (UTF-8 decode contiguous bytes, replacing invalid sequences with U+FFFD)
 * 5. Strip(" ", start = 1, stop = 0)
 */
class CohereTokenizer(
    private val idToToken: Array<String?>,
    private val specialTokenIds: Set<Int>
) {
    val vocabSize: Int get() = idToToken.size

    fun tokenForId(id: Int): String? =
        if (id in idToToken.indices) idToToken[id] else null

    fun isSpecial(id: Int): Boolean = id in specialTokenIds

    fun decode(tokenIds: IntArray, skipSpecialTokens: Boolean = true): String {
        if (tokenIds.isEmpty()) return ""

        val byteOut = ByteArrayOutputStream(tokenIds.size * 4)
        for (id in tokenIds) {
            if (skipSpecialTokens && id in specialTokenIds) continue
            val token = tokenForId(id) ?: continue

            val byteVal = parseByteFallbackToken(token)
            if (byteVal >= 0) {
                byteOut.write(byteVal)
            } else {
                val replaced = token.replace(METASPACE, ' ')
                byteOut.write(replaced.toByteArray(StandardCharsets.UTF_8))
            }
        }

        val fused = String(byteOut.toByteArray(), StandardCharsets.UTF_8)
        // Strip(content = " ", start = 1, stop = 0)
        return if (fused.startsWith(" ")) fused.substring(1) else fused
    }

    fun decode(tokenIds: List<Int>, skipSpecialTokens: Boolean = true): String =
        decode(tokenIds.toIntArray(), skipSpecialTokens)

    companion object {
        private const val METASPACE = '\u2581' // '▁'

        internal fun parseByteFallbackToken(token: String): Int {
            if (token.length != 6) return -1
            if (token[0] != '<' || token[1] != '0' || token[2] != 'x' || token[5] != '>') return -1
            val hi = hexDigit(token[3])
            val lo = hexDigit(token[4])
            if (hi < 0 || lo < 0) return -1
            return (hi shl 4) or lo
        }

        private fun hexDigit(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'A'..'F' -> c - 'A' + 10
            in 'a'..'f' -> c - 'a' + 10
            else -> -1
        }

        fun loadFromFile(file: File): CohereTokenizer =
            FileInputStream(file).use { loadFromStream(it) }

        fun loadFromStream(stream: InputStream): CohereTokenizer {
            val vocabMap = HashMap<Int, String>(16_384)
            val specialIds = HashSet<Int>(256)
            var maxId = -1

            JsonReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "added_tokens" -> {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                var id = -1
                                var content: String? = null
                                var special = false
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "id" -> id = reader.nextInt()
                                        "content" -> content = reader.nextString()
                                        "special" -> special = reader.nextBoolean()
                                        else -> reader.skipValue()
                                    }
                                }
                                reader.endObject()
                                if (id >= 0 && content != null) {
                                    vocabMap[id] = content
                                    if (id > maxId) maxId = id
                                    if (special) specialIds.add(id)
                                }
                            }
                            reader.endArray()
                        }
                        "model" -> {
                            reader.beginObject()
                            while (reader.hasNext()) {
                                if (reader.nextName() == "vocab") {
                                    reader.beginObject()
                                    while (reader.hasNext()) {
                                        val token = reader.nextName()
                                        val id = reader.nextInt()
                                        vocabMap[id] = token
                                        if (id > maxId) maxId = id
                                    }
                                    reader.endObject()
                                } else {
                                    reader.skipValue()
                                }
                            }
                            reader.endObject()
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            }

            val size = maxId + 1
            val idToToken = arrayOfNulls<String>(size)
            for ((id, token) in vocabMap) {
                if (id in 0 until size) {
                    idToToken[id] = token
                }
            }
            return CohereTokenizer(idToToken, specialIds)
        }
    }
}
