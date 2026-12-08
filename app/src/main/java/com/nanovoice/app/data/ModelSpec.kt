package com.nanovoice.app.data

import java.io.File

data class ModelFileSpec(
    val relativePath: String,
    val expectedBytes: Long,
    val sha256: String
) {
    fun downloadUrl(baseUrl: String = ModelSpec.HF_RESOLVE_BASE_URL): String =
        "$baseUrl/$relativePath"
}

object ModelSpec {
    const val REPO_ID = "melser/cohere-transcribe-2.0-nano-onnx"
    const val MODEL_DIR_NAME = "cohere-transcribe-2-nano"
    const val HF_RESOLVE_BASE_URL =
        "https://huggingface.co/melser/cohere-transcribe-2.0-nano-onnx/resolve/main"

    /**
     * Exact file inventory and SHA-256 checksums from melser/cohere-transcribe-2.0-nano-onnx SHA256SUMS.
     * Small metadata files come first so fast failures happen early; large external weight files follow.
     */
    val REQUIRED_FILES: List<ModelFileSpec> = listOf(
        ModelFileSpec(
            relativePath = "manifest.json",
            expectedBytes = 19_392L,
            sha256 = "fe3f063d2258a27134566fab12b2c003671ca0dec66fd292781956a0c2a1b14e"
        ),
        ModelFileSpec(
            relativePath = "model_io.json",
            expectedBytes = 8_117L,
            sha256 = "9394aca18a4cc520fc36f7feb8c3a27c352b9f7c7851c529d1eab0626b8486a4"
        ),
        ModelFileSpec(
            relativePath = "frontend.f32",
            expectedBytes = 133_184L,
            sha256 = "9146ac7cbdcc9daa9d28e4ef7ee9959b44a6990a30e8af2698ead4ab49176f9f"
        ),
        ModelFileSpec(
            relativePath = "tokenizer.json",
            expectedBytes = 1_816_684L,
            sha256 = "e1d0e811976d86979b8d4320d26b52c626b45588b1d9bb39846613bdb054fee5"
        ),
        ModelFileSpec(
            relativePath = "cache_init/model.onnx",
            expectedBytes = 13_286L,
            sha256 = "32736cb129c7929aa5b2e37ae864981eff86832c7e66c1f39ed1c873d48e0f15"
        ),
        ModelFileSpec(
            relativePath = "cache_init/model.onnx.data",
            expectedBytes = 5_734_400L,
            sha256 = "d9b3bc0ec71c2166733d0c6bf0bd11cdbf305ea2d50c0f1c997e2ae6b8d1a438"
        ),
        ModelFileSpec(
            relativePath = "decoder/model.onnx",
            expectedBytes = 81_613L,
            sha256 = "217598cecc5bd27cfea934d73c6985d8e603d95500629db2e4116bbcd30f8ca4"
        ),
        ModelFileSpec(
            relativePath = "decoder/model.onnx.data",
            expectedBytes = 103_862_272L,
            sha256 = "d920308c540eda9bbd5b704ceb0abfc4bc89c8621c86903418baf24c3a786369"
        ),
        ModelFileSpec(
            relativePath = "encoder/model.onnx",
            expectedBytes = 525_638L,
            sha256 = "843be8dcae072d316b6f6bbe3fe2f11ecf5c61db4d467d23479d3a155478d364"
        ),
        ModelFileSpec(
            relativePath = "encoder/model.onnx.data",
            expectedBytes = 369_399_808L,
            sha256 = "8447360f0ff3d0996b83f4864ff0e4a01649c5e06225a7fa4a8b222d72f22870"
        )
    )

    val TOTAL_BYTES: Long = REQUIRED_FILES.sumOf { it.expectedBytes }

    fun modelRootDir(filesDir: File): File = File(File(filesDir, "models"), MODEL_DIR_NAME)

    fun isQuickReady(modelDir: File): Boolean {
        if (!modelDir.isDirectory) return false
        return REQUIRED_FILES.all { spec ->
            val f = File(modelDir, spec.relativePath)
            f.isFile && f.length() == spec.expectedBytes
        }
    }

    fun parseSha256Sums(content: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        content.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val parts = line.split(Regex("\\s+"), limit = 2)
            if (parts.size == 2) {
                val hash = parts[0].lowercase()
                val path = parts[1].trimStart('*').trim()
                if (hash.length == 64 && path.isNotEmpty()) {
                    result[path] = hash
                }
            }
        }
        return result
    }
}
